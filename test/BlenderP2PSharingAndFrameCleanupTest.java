import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import com.campusgrid.core.*;
import com.campusgrid.agent.network.AgentPeerServer;
import com.campusgrid.agent.network.PayloadListener;
import com.campusgrid.agent.blender.BlenderInstaller;

/**
 * End-to-End Integration Test for:
 * 1. Post-transfer frame cleanup on Agent nodes (verifying PNG/JPG frames are removed while .blend files remain).
 * 2. AgentPeerServer P2P Blender archive hosting and streaming over HTTP.
 * 3. Master WorkerRegistry seeder selection and peer-first routing with Master fallback.
 * 4. BlenderInstaller composite URL parsing and download fallback handling.
 */
public class BlenderP2PSharingAndFrameCleanupTest {

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================================");
        System.out.println("  RUNNING BLENDER P2P SHARING & FRAME CLEANUP INTEGRATION TESTS  ");
        System.out.println("=================================================================");

        testAgentFrameCleanup();
        testAgentPeerServerAndStreaming();
        testMasterSeederSelection();
        testBlenderInstallerUrlParsing();

        System.out.println("\n>>> ALL P2P SHARING & FRAME CLEANUP TESTS PASSED SUCCESSFULLY! <<<");
    }

    private static void testAgentFrameCleanup() throws Exception {
        System.out.println("\n[TEST 1] Testing Agent Post-Transfer Frame Cleanup...");
        String testJobId = "JOB_CLEANUP_VERIFY_" + System.currentTimeMillis();
        Path jobDir = Paths.get("output", testJobId);
        Files.createDirectories(jobDir);

        Path frame1 = jobDir.resolve("frame_0001.png");
        Path frame2 = jobDir.resolve("frame_0002.png");
        Path frame3 = jobDir.resolve("frame_0003.jpg");
        Path sceneBlend = jobDir.resolve("project_scene.blend");

        // Write dummy data
        Files.write(frame1, new byte[]{ 1, 2, 3, 4 });
        Files.write(frame2, new byte[]{ 5, 6, 7, 8 });
        Files.write(frame3, new byte[]{ 9, 10, 11, 12 });
        Files.write(sceneBlend, new byte[]{ 'B', 'L', 'E', 'N', 'D', 'E', 'R' });

        assert Files.exists(frame1) : "frame_0001.png should exist before cleanup";
        assert Files.exists(frame2) : "frame_0002.png should exist before cleanup";
        assert Files.exists(frame3) : "frame_0003.jpg should exist before cleanup";
        assert Files.exists(sceneBlend) : "project_scene.blend should exist before cleanup";

        List<String> renderedFiles = Arrays.asList(frame1.toAbsolutePath().toString(), frame2.toAbsolutePath().toString());

        // Invoke cleanup
        PayloadListener.cleanUpRenderedFiles(renderedFiles, jobDir.toAbsolutePath().toString(), testJobId);

        // Verify frame files are gone
        assert !Files.exists(frame1) : "frame_0001.png must be deleted after cleanup";
        assert !Files.exists(frame2) : "frame_0002.png must be deleted after cleanup";
        assert !Files.exists(frame3) : "frame_0003.jpg must be deleted after cleanup";

        // CRITICAL: project_scene.blend must NOT be deleted!
        assert Files.exists(sceneBlend) : "project_scene.blend MUST NOT be deleted by frame cleanup!";
        System.out.println("[TEST 1] ✓ Rendered frames deleted cleanly; .blend project files safely preserved.");

        // Cleanup test directory
        Files.deleteIfExists(sceneBlend);
        Files.deleteIfExists(jobDir);
    }

    private static void testAgentPeerServerAndStreaming() throws Exception {
        System.out.println("\n[TEST 2] Testing AgentPeerServer P2P Hosting & Streaming...");
        int testPort = 8089;
        boolean started = AgentPeerServer.start(testPort);
        assert started : "AgentPeerServer must start successfully";
        int boundPort = AgentPeerServer.getPort();
        System.out.println("[TEST 2] AgentPeerServer bound to port: " + boundPort);

        // Ping test
        URL pingUrl = new URL("http://localhost:" + boundPort + "/api/peer/ping");
        HttpURLConnection pingConn = (HttpURLConnection) pingUrl.openConnection();
        assert pingConn.getResponseCode() == 200 : "Ping endpoint must return 200";
        String pingResp = new String(pingConn.getInputStream().readAllBytes());
        assert "PONG".equals(pingResp.trim()) : "Ping must return PONG";
        pingConn.disconnect();

        // Create a mock archive file (> 10MB)
        File dlDir = new File("./downloads");
        if (!dlDir.exists()) dlDir.mkdirs();
        File mockArchive = new File(dlDir, "blender-5.2.1-linux-x64.tar.xz");

        byte[] chunk = new byte[1024 * 1024]; // 1MB
        Arrays.fill(chunk, (byte) 0xAA);
        try (FileOutputStream fos = new FileOutputStream(mockArchive)) {
            for (int i = 0; i < 11; i++) { // Write 11 MB
                fos.write(chunk);
            }
        }

        try {
            // Register archive
            AgentPeerServer.notifyArchiveDownloaded(mockArchive);
            assert AgentPeerServer.hasCachedArchive() : "AgentPeerServer should report hasCachedArchive = true";
            assert AgentPeerServer.hasArchive("linux", "x64", "5.2.1") : "AgentPeerServer should have linux 5.2.1 archive";

            // Status endpoint test
            URL statusUrl = new URL("http://localhost:" + boundPort + "/api/peer/status");
            HttpURLConnection statusConn = (HttpURLConnection) statusUrl.openConnection();
            assert statusConn.getResponseCode() == 200 : "Status endpoint must return 200";
            String statusJson = new String(statusConn.getInputStream().readAllBytes());
            System.out.println("[TEST 2] /api/peer/status -> " + statusJson);
            assert statusJson.contains("\"hasArchive\":true") : "Status JSON must indicate hasArchive: true";
            statusConn.disconnect();

            // Download endpoint test
            URL dlUrl = new URL("http://localhost:" + boundPort + "/download/blender?os=linux&arch=x64&version=5.2.1");
            HttpURLConnection dlConn = (HttpURLConnection) dlUrl.openConnection();
            int respCode = dlConn.getResponseCode();
            System.out.println("[TEST 2] GET /download/blender -> HTTP " + respCode);
            assert respCode == 200 : "Download endpoint must return 200 OK for cached archive";
            long streamLen = dlConn.getContentLengthLong();
            assert streamLen == mockArchive.length() : "Content-Length header must match archive size";
            assert dlConn.getInputStream().readAllBytes().length == mockArchive.length() : "Downloaded bytes length mismatch";
            dlConn.disconnect();

            System.out.println("[TEST 2] ✓ AgentPeerServer successfully served 11MB archive to peer client over HTTP.");
        } finally {
            AgentPeerServer.stop();
            mockArchive.delete();
        }
    }

    private static void testMasterSeederSelection() {
        System.out.println("\n[TEST 3] Testing Master Node findBestBlenderSeeder Selection...");
        WorkerRegistry registry = new WorkerRegistry();

        WorkerState targetWorker = new WorkerState("agent-requester", "192.168.1.101", null, null);
        targetWorker.setOsName("Linux Ubuntu 24.04");
        targetWorker.setPeerPort(8085);
        targetWorker.setHasBlenderArchive(false);
        registry.registerWorker(targetWorker);

        // Case A: No seeders online
        WorkerState seederNone = registry.findBestBlenderSeeder("agent-requester", "linux", "x64");
        assert seederNone == null : "Should be null when no seeders exist";

        // Case B: Worker on Windows has archive, but target needs Linux
        WorkerState winSeeder = new WorkerState("agent-win", "192.168.1.102", null, null);
        winSeeder.setOsName("Windows 11");
        winSeeder.setPeerPort(8085);
        winSeeder.setHasBlenderArchive(true);
        registry.registerWorker(winSeeder);

        WorkerState seederMismatchedOs = registry.findBestBlenderSeeder("agent-requester", "linux", "x64");
        assert seederMismatchedOs == null : "Mismatched OS seeder should not be selected";

        // Case C: Matching Linux seeder online
        WorkerState linuxSeeder = new WorkerState("agent-linux-seeder", "192.168.1.103", null, null);
        linuxSeeder.setOsName("Linux Debian");
        linuxSeeder.setPeerPort(8085);
        linuxSeeder.setHasBlenderArchive(true);
        registry.registerWorker(linuxSeeder);

        WorkerState selectedSeeder = registry.findBestBlenderSeeder("agent-requester", "linux", "x64");
        assert selectedSeeder != null : "Matching seeder must be selected";
        assert "agent-linux-seeder".equals(selectedSeeder.getWorkerId()) : "Wrong seeder selected: " + selectedSeeder.getWorkerId();
        System.out.println("[TEST 3] ✓ Master correctly selected LAN peer seeder: " + selectedSeeder.getWorkerId() + " (" + selectedSeeder.getIpAddress() + ":" + selectedSeeder.getPeerPort() + ")");
    }

    private static void testBlenderInstallerUrlParsing() {
        System.out.println("\n[TEST 4] Testing BlenderInstaller Composite URL Parsing...");

        String peerUrl = "http://192.168.1.50:8085/download/blender?os=linux&arch=x64&version=5.2.1";
        String masterUrl = "http://192.168.1.10:8081/download/blender?os=linux&arch=x64&version=5.2.1";
        String compositeUrl = peerUrl + "&fallback=" + URLEncoder.encode(masterUrl, java.nio.charset.StandardCharsets.UTF_8);

        BlenderInstaller.DownloadTargets targets = BlenderInstaller.parseDownloadTargets(compositeUrl);

        assert targets.isPeerUrl : "Should be detected as peer URL";
        assert peerUrl.equals(targets.primaryUrl) : "Primary URL mismatch: " + targets.primaryUrl;
        assert masterUrl.equals(targets.fallbackUrl) : "Fallback URL mismatch: " + targets.fallbackUrl;

        System.out.println("[TEST 4] ✓ Composite URL parsed correctly: Primary=" + targets.primaryUrl + " | Fallback=" + targets.fallbackUrl);
    }
}
