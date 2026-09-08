package com.campusgrid.agent.blender;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Collections;
import com.campusgrid.agent.network.MasterConnection;

/**
 * Sends task/render execution progress updates and live frame tiles back to the Master node.
 *
 * <p>Behaviour:
 * <ul>
 *   <li>Non-forced status reports are rate-limited to one per 200 ms to avoid flooding
 *       the network during high-frequency Cycles sample progress lines.</li>
 *   <li>{@link #streamFrame} encodes each completed PNG as a {@link RenderResult}
 *       "CHUNK" packet and sends it immediately so the Master dashboard can display
 *       frames in real time as they are saved by Blender.</li>
 * </ul>
 */
public class ProgressReporter {

    private final MasterConnection connection;
    private final String workerId;

    /** Minimum interval between non-forced status reports (milliseconds). */
    private static final long RATE_LIMIT_MS = 200;

    private long lastReportTime = 0;

    /**
     * Constructs a ProgressReporter; worker ID is resolved from the socket endpoint.
     *
     * @param connection the active MasterConnection instance.
     */
    public ProgressReporter(MasterConnection connection) {
        this.connection = connection;
        this.workerId   = determineWorkerId(connection);
    }

    /**
     * Constructs a ProgressReporter with an explicit worker ID.
     *
     * @param connection the active MasterConnection instance.
     * @param workerId   explicit worker identifier (falls back to socket if null).
     */
    public ProgressReporter(MasterConnection connection, String workerId) {
        this.connection = connection;
        this.workerId   = (workerId != null) ? workerId : determineWorkerId(connection);
    }

    // ── Public API ──────────────────────────────────────────────────────────

    /**
     * Sends a simple legacy progress string: {@code "jobId workerId currentFrame totalFrames pct"}.
     */
    public void reportProgress(String jobId, int currentFrame, int totalFrames, double percentage) {
        String msg = String.format("%s %s %d %d %.2f",
                jobId, workerId, currentFrame, totalFrames, percentage);
        System.out.println("[PROGRESS] Sending update: " + msg);
        trySend(msg);
    }

    /**
     * Streams a freshly completed rendered frame file to the Master node immediately.
     *
     * <p>The frame is wrapped in a {@link RenderResult} with status {@code "CHUNK"} so
     * the Master can distinguish live tile packets from the final completion result.
     * This enables real-time frame-tile rendering on the dashboard.
     *
     * @param jobId       the active render job ID.
     * @param frameNumber the frame index that was just completed.
     * @param frameFile   the PNG (or other image) file written by Blender.
     */
    public void streamFrame(String jobId, int frameNumber, File frameFile) {
        if (connection == null || !connection.isConnected()) return;
        if (frameFile == null || !frameFile.exists() || frameFile.length() == 0) return;

        try {
            // Zip the single frame so it travels via the same RenderResult wire format
            // as the final result, allowing the Master to handle both identically.
            byte[] zipped = zipSingleFile(frameFile);

            RenderResult chunk = new RenderResult(
                    jobId,
                    workerId,
                    Collections.singletonList(frameFile.getAbsolutePath()),
                    0L,
                    "CHUNK",
                    zipped
            );
            connection.sendObject(chunk);
            System.out.printf("[PROGRESS] ➔ Streamed live frame #%d (%s, %d bytes zipped) to Master%n",
                    frameNumber, frameFile.getName(), zipped.length);
        } catch (Exception e) {
            System.err.println("[PROGRESS] Failed streaming frame " + frameNumber
                    + ": " + e.getMessage());
        }
    }

    /** Zips a single file into a byte array suitable for the RenderResult payload. */
    private static byte[] zipSingleFile(File file) throws java.io.IOException {
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(baos);
             java.io.FileInputStream fis = new java.io.FileInputStream(file)) {
            zos.putNextEntry(new java.util.zip.ZipEntry(file.getName()));
            byte[] buf = new byte[8192];
            int len;
            while ((len = fis.read(buf)) >= 0) {
                zos.write(buf, 0, len);
            }
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    /**
     * Sends a detailed {@link BlenderStatusReport} to the Master node.
     *
     * <p>Non-forced calls are rate-limited to {@value #RATE_LIMIT_MS} ms to prevent
     * network flooding during high-frequency Cycles sample lines.
     *
     * @param jobId          active render job ID.
     * @param currentFrame   frame currently being processed or just completed.
     * @param totalFrames    total frames in the job slice.
     * @param percentage     completion percentage (0.0 – 100.0).
     * @param renderFps      render speed in frames-per-second (−1 if unknown).
     * @param state          state string: READY | BUSY | RENDERING | CANCELLED | FAILED | COMPLETED.
     * @param blenderVersion installed Blender version string.
     * @param force          true to bypass rate-limiting (use for state transitions).
     */
    public void reportStatus(
            String jobId,
            int currentFrame,
            int totalFrames,
            double percentage,
            double renderFps,
            String state,
            String blenderVersion,
            boolean force
    ) {
        long now = System.currentTimeMillis();
        if (!force && (now - lastReportTime < RATE_LIMIT_MS)) {
            return;
        }
        lastReportTime = now;

        BlenderStatusReport report = new BlenderStatusReport(
                workerId,
                jobId,
                currentFrame,
                totalFrames,
                percentage,
                renderFps,
                com.campusgrid.agent.os.LinuxTelemetry.getCpuTemperature(),
                state,
                blenderVersion
        );
        System.out.println("[PROGRESS] Reporting Status: " + report);
        trySend(report);
    }

    /**
     * Returns the resolved worker ID for this reporter.
     */
    public String getWorkerId() {
        return workerId;
    }

    // ── Private helpers ─────────────────────────────────────────────────────

    private void trySend(Object payload) {
        if (connection != null && connection.isConnected()) {
            try {
                connection.sendObject(payload);
            } catch (IOException e) {
                System.err.println("[PROGRESS] Send failed: " + e.getMessage());
            }
        }
    }

    private static volatile String cachedLocalHost = null;

    private static String getCachedLocalHost() {
        if (cachedLocalHost == null) {
            try {
                cachedLocalHost = InetAddress.getLocalHost().getHostAddress();
            } catch (Exception e) {
                cachedLocalHost = "127.0.0.1";
            }
        }
        return cachedLocalHost;
    }

    /**
     * Resolves the unique worker ID from socket metadata (IP:port) or hostname.
     */
    private static String determineWorkerId(MasterConnection conn) {
        try {
            if (conn != null && conn.getSocket() != null) {
                String ip   = conn.getSocket().getLocalAddress().getHostAddress();
                int    port = conn.getSocket().getLocalPort();
                return ip + ":" + port;
            }
            return getCachedLocalHost();
        } catch (Exception e) {
            return "unknown-worker";
        }
    }
}
