package com.campusgrid.agent.network;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * Embedded peer-to-peer HTTP file server hosted on each Agent Node.
 * <p>
 * Enables agent workstations on the same LAN subnet to share downloaded Blender
 * installer archives (.tar.xz, .zip, .dmg) directly with one another, avoiding
 * port saturation and excessive bandwidth consumption on the Master Node machine.
 * </p>
 */
public class AgentPeerServer {

    public static final int DEFAULT_PORT = 8085;
    private static final int MAX_PORT_ATTEMPTS = 15;

    private static volatile HttpServer server;
    private static volatile int activePort = -1;
    private static volatile boolean running = false;

    // Cache of known locally available archive files
    private static final Map<String, File> cachedArchives = new ConcurrentHashMap<>();

    /**
     * Starts the peer HTTP file server on the default port (8085), rolling over
     * to subsequent ports if already in use.
     */
    public static synchronized boolean start() {
        return start(DEFAULT_PORT);
    }

    /**
     * Starts the peer HTTP file server on the specified port.
     */
    public static synchronized boolean start(int preferredPort) {
        if (running && server != null) {
            return true;
        }

        scanLocalArchives();

        int targetPort = preferredPort;
        for (int i = 0; i < MAX_PORT_ATTEMPTS; i++) {
            try {
                int testPort = (targetPort == 0) ? 0 : (preferredPort + i);
                server = HttpServer.create(new InetSocketAddress(testPort), 50);
                activePort = server.getAddress().getPort();
                break;
            } catch (IOException e) {
                if (targetPort == 0) {
                    System.err.println("[PEER-SERVER-ERR] Failed binding dynamic port: " + e.getMessage());
                    return false;
                }
                // Port in use, continue scanning
            }
        }

        if (server == null) {
            System.err.println("[PEER-SERVER-ERR] Unable to bind peer file server to any port in range " + preferredPort + "-" + (preferredPort + MAX_PORT_ATTEMPTS));
            return false;
        }

        server.createContext("/download/blender", new PeerBlenderDownloadHandler());
        server.createContext("/api/peer/status", new PeerStatusHandler());
        server.createContext("/api/peer/ping", exchange -> {
            byte[] resp = "PONG".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });

        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "AgentPeerServer-Worker");
            t.setDaemon(true);
            return t;
        }));

        server.start();
        running = true;
        System.out.printf("[PEER-SERVER] ✓ LAN P2P Blender Seeder started on port %d (Cached Archives: %d)\n",
                activePort, cachedArchives.size());
        return true;
    }

    /**
     * Gracefully stops the peer HTTP file server.
     */
    public static synchronized void stop() {
        if (server != null) {
            try {
                server.stop(0);
                System.out.println("[PEER-SERVER] Stopped.");
            } catch (Exception ignored) {}
            server = null;
        }
        running = false;
        activePort = -1;
    }

    public static boolean isRunning() {
        return running;
    }

    public static int getPort() {
        return activePort;
    }

    /**
     * Checks whether this node currently possesses any valid Blender archive (> 10MB).
     */
    public static boolean hasCachedArchive() {
        scanLocalArchives();
        return !cachedArchives.isEmpty();
    }

    /**
     * Checks if this node possesses a cached archive matching the requested OS, architecture, or version.
     */
    public static boolean hasArchive(String os, String arch, String version) {
        return findArchive(os, arch, version) != null;
    }

    /**
     * Explicitly registers a freshly downloaded or verified archive file.
     */
    public static void notifyArchiveDownloaded(File file) {
        if (file != null && file.exists() && file.isFile() && file.length() > 10_000_000) {
            cachedArchives.put(file.getName().toLowerCase(), file);
            System.out.printf("[PEER-SERVER] Registered Blender archive for LAN seeding: %s (%.1f MB)\n",
                    file.getName(), file.length() / (1024.0 * 1024.0));
        }
    }

    /**
     * Returns a list of filenames for all currently cached archives.
     */
    public static List<String> getCachedArchiveNames() {
        scanLocalArchives();
        return new ArrayList<>(cachedArchives.keySet());
    }

    /**
     * Searches common directories on the agent machine for existing Blender archive files.
     */
    public static synchronized void scanLocalArchives() {
        List<File> searchDirs = new ArrayList<>();
        searchDirs.add(new File("./downloads"));
        searchDirs.add(new File("./blender_archives"));
        searchDirs.add(new File("./blender_archives/linux"));
        searchDirs.add(new File("./blender_archives/windows"));
        searchDirs.add(new File("./blender_archives/macos"));
        searchDirs.add(new File("downloads"));
        searchDirs.add(new File("."));

        for (File dir : searchDirs) {
            if (!dir.exists() || !dir.isDirectory()) continue;
            File[] files = dir.listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (f.isFile() && f.length() > 10_000_000) {
                    String name = f.getName().toLowerCase();
                    if (name.contains("blender") && (name.endsWith(".tar.xz") || name.endsWith(".zip") || name.endsWith(".dmg") || name.endsWith(".tar.gz"))) {
                        cachedArchives.putIfAbsent(name, f);
                    }
                }
            }
        }
    }

    /**
     * Resolves the best available local archive file matching OS, architecture, and version.
     */
    public static File findArchive(String os, String arch, String version) {
        scanLocalArchives();
        if (cachedArchives.isEmpty()) {
            return null;
        }

        String osKey = (os != null) ? os.toLowerCase().trim() : "";
        String archKey = (arch != null) ? arch.toLowerCase().trim() : "";
        String verKey = (version != null) ? version.toLowerCase().trim() : "";

        // 1. Exact version + OS match
        for (File f : cachedArchives.values()) {
            String name = f.getName().toLowerCase();
            boolean matchOs = osKey.isEmpty() || matchesOs(name, osKey);
            boolean matchVer = verKey.isEmpty() || name.contains(verKey);
            boolean matchArch = archKey.isEmpty() || name.contains(archKey);
            if (matchOs && matchVer && matchArch) {
                return f;
            }
        }

        // 2. OS match
        if (!osKey.isEmpty()) {
            for (File f : cachedArchives.values()) {
                String name = f.getName().toLowerCase();
                if (matchesOs(name, osKey)) {
                    return f;
                }
            }
        }

        // 3. Fallback: Any valid Blender archive
        for (File f : cachedArchives.values()) {
            if (f.exists() && f.length() > 10_000_000) {
                return f;
            }
        }

        return null;
    }

    private static boolean matchesOs(String filename, String os) {
        if (os.contains("win")) {
            return filename.contains("win") || filename.endsWith(".zip");
        } else if (os.contains("linux")) {
            return filename.contains("linux") || filename.endsWith(".tar.xz") || filename.endsWith(".tar.gz");
        } else if (os.contains("mac")) {
            return filename.contains("mac") || filename.contains("darwin") || filename.endsWith(".dmg");
        }
        return false;
    }

    private static Map<String, String> parseQueryParams(String query) {
        Map<String, String> params = new HashMap<>();
        if (query == null || query.trim().isEmpty()) return params;
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            int idx = pair.indexOf("=");
            if (idx > 0 && idx < pair.length() - 1) {
                params.put(pair.substring(0, idx).toLowerCase(), pair.substring(idx + 1));
            }
        }
        return params;
    }

    /**
     * Handles /download/blender requests from peer agent nodes over LAN.
     */
    private static class PeerBlenderDownloadHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            if ("OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
                exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
                return;
            }

            Map<String, String> params = parseQueryParams(exchange.getRequestURI().getQuery());
            String os = params.getOrDefault("os", "");
            String arch = params.getOrDefault("arch", "");
            String ver = params.getOrDefault("version", "");

            File archive = findArchive(os, arch, ver);

            if (archive == null || !archive.exists() || !archive.isFile()) {
                String notFoundJson = "{\"error\":\"No cached Blender archive found on peer\",\"peerPort\":" + activePort + "}";
                byte[] bytes = notFoundJson.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
                exchange.sendResponseHeaders(404, bytes.length);
                try (OutputStream osStream = exchange.getResponseBody()) {
                    osStream.write(bytes);
                }
                return;
            }

            String contentType = "application/octet-stream";
            String lowerName = archive.getName().toLowerCase();
            if (lowerName.endsWith(".zip")) {
                contentType = "application/zip";
            } else if (lowerName.endsWith(".tar.xz")) {
                contentType = "application/x-xz";
            } else if (lowerName.endsWith(".dmg")) {
                contentType = "application/x-apple-diskimage";
            }

            long fileLength = archive.length();
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"" + archive.getName() + "\"");
            exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");

            String clientIp = exchange.getRemoteAddress() != null ? exchange.getRemoteAddress().getAddress().getHostAddress() : "unknown";
            System.out.printf("[PEER-SERVER] ➔ Streaming Blender archive [%s] (%.1f MB) to peer [%s]...\n",
                    archive.getName(), fileLength / (1024.0 * 1024.0), clientIp);

            if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(200, fileLength);
                exchange.close();
                return;
            }

            exchange.sendResponseHeaders(200, fileLength);
            try (InputStream in = new FileInputStream(archive);
                 OutputStream out = exchange.getResponseBody()) {
                byte[] buffer = new byte[131072]; // 128KB buffer for high-speed LAN transfer
                int bytesRead;
                while ((bytesRead = in.read(buffer)) != -1) {
                    out.write(buffer, 0, bytesRead);
                }
                out.flush();
            }

            System.out.printf("[PEER-SERVER] ✓ Finished streaming [%s] to peer [%s].\n",
                    archive.getName(), clientIp);
        }
    }

    /**
     * Handles /api/peer/status queries.
     */
    private static class PeerStatusHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");

            List<String> names = getCachedArchiveNames();
            StringBuilder sb = new StringBuilder();
            sb.append("{");
            sb.append("\"status\":\"READY\",");
            sb.append("\"peerPort\":").append(activePort).append(",");
            sb.append("\"hasArchive\":").append(!names.isEmpty()).append(",");
            sb.append("\"archiveCount\":").append(names.size()).append(",");
            sb.append("\"archives\":[");
            for (int i = 0; i < names.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append("\"").append(names.get(i)).append("\"");
            }
            sb.append("]}");

            byte[] resp = sb.toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        }
    }
}
