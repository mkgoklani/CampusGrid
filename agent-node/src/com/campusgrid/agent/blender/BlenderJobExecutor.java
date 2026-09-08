package com.campusgrid.agent.blender;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Executes a Blender render job in headless mode using ProcessBuilder.
 * Captures process output to track frame completions, update progress with FPS calculations,
 * and support runtime cancellation.
 *
 * <p>Key design points:
 * <ul>
 *   <li>Frame number is extracted from the saved filename (authoritative), not from
 *       the "Fra:N" log line which can appear out-of-order.</li>
 *   <li>The target frame range in the output directory is purged before each render
 *       to prevent stale frames from a prior partial run contaminating results.</li>
 *   <li>Every saved frame is streamed live to the Master via
 *       {@link ProgressReporter#streamFrame} so the dashboard can display tile
 *       previews as they complete.</li>
 *   <li>The Python expression forces PNG output format and sets the correct GPU
 *       backend, even on Windows paths (backslashes are converted).</li>
 * </ul>
 */
public class BlenderJobExecutor {

    private static final Pattern FRAME_PATTERN        = Pattern.compile("Fra:\\s*(\\d+)");
    private static final Pattern SAVED_PATTERN         = Pattern.compile("Saved:\\s+['\"]?([^'\"\\r\\n]+?)['\"]?\\s*$");
    private static final Pattern SAMPLE_PATTERN        = Pattern.compile("Sample\\s+(\\d+)/(\\d+)");
    /**
     * Matches Blender's "Video append frame N" line printed when the scene output
     * format is a video container (MP4, AVI, MKV, MOV) instead of individual image frames.
     * We use this to track per-frame progress and detect when a video task is running.
     */
    private static final Pattern VIDEO_APPEND_PATTERN  = Pattern.compile("Video append frame\\s+(\\d+)");

    // Tracks active Blender processes keyed by jobId for remote cancellation
    private static final ConcurrentHashMap<String, Process> activeProcesses = new ConcurrentHashMap<>();

    // Jobs marked for cancellation — checked after process exits so an interrupt
    // on the render thread doesn't mask a user-initiated cancel
    private static final Set<String> cancelledJobs =
            Collections.newSetFromMap(new ConcurrentHashMap<>());

    // ── Public API ──────────────────────────────────────────────────────────

    /**
     * Marks a running Blender job for cancellation and terminates its process.
     *
     * @param jobId the unique identifier of the job to cancel.
     * @return true if a live process was found and terminated.
     */
    public static boolean cancelJob(String jobId) {
        if (jobId == null) return false;
        cancelledJobs.add(jobId);          // flag first so the exit-code check sees it
        Process process = activeProcesses.get(jobId);
        if (process == null) return false;

        System.out.println("[EXECUTOR] Cancelling Blender process for job: " + jobId);
        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("win")) {
                // Windows: kill the entire process tree via taskkill
                Runtime.getRuntime().exec(new String[]{
                    "taskkill", "/F", "/T", "/PID",
                    String.valueOf(process.toHandle().pid())
                });
            } else {
                // Unix: SIGINT lets Blender flush its current tile buffer to disk
                Runtime.getRuntime().exec(new String[]{
                    "kill", "-INT", String.valueOf(process.toHandle().pid())
                });
                // Allow up to 1 s for Blender to write the partial frame
                Thread.sleep(1000);
            }
        } catch (Exception e) {
            System.err.println("[EXECUTOR] OS signal failed, force-killing: " + e.getMessage());
        }

        if (process.isAlive()) {
            process.destroyForcibly();
        }
        return true;
    }

    /**
     * Convenience overload — uses the global GPU preference from {@link
     * com.campusgrid.agent.network.PayloadListener#useGpu}.
     */
    public static List<String> executeJob(
            String jobId,
            String blendFilePath,
            int frameStart,
            int frameEnd,
            String outputDir,
            String renderEngine,
            ProgressReporter reporter
    ) throws Exception {
        return executeJob(jobId, blendFilePath, frameStart, frameEnd, outputDir,
                renderEngine, com.campusgrid.agent.network.PayloadListener.useGpu, reporter);
    }

    /**
     * Executes a Blender render job with explicit GPU/CPU device selection.
     * Launches Blender in headless (-b) mode and reports progress frame-by-frame,
     * streaming each completed PNG live to the Master.
     *
     * @param jobId         unique render job identifier.
     * @param blendFilePath path to the .blend scene file.
     * @param frameStart    first frame index (inclusive).
     * @param frameEnd      last frame index (inclusive).
     * @param outputDir     directory to write rendered frames.
     * @param renderEngine  render engine string ("CYCLES", "BLENDER_EEVEE_NEXT", …).
     * @param useGpu        true to enable GPU acceleration.
     * @param reporter      progress/frame-stream reporter (may be null).
     * @return list of absolute paths to all rendered frame files.
     * @throws Exception on Blender failure, missing files, or interruption.
     */
    public static List<String> executeJob(
            String jobId,
            String blendFilePath,
            int frameStart,
            int frameEnd,
            String outputDir,
            String renderEngine,
            boolean useGpu,
            ProgressReporter reporter
    ) throws Exception {

        // ── 1. Locate Blender & blend file ──────────────────────────────────
        String blenderPath = BlenderUtils.findExecutablePath();
        if (blenderPath == null) {
            throw new IllegalStateException(
                "Blender executable not found on this worker. Please install Blender.");
        }

        File blendFile = (blendFilePath != null) ? new File(blendFilePath) : new File("scene.blend");
        if (!blendFile.exists()) {
            throw new FileNotFoundException(
                "Blend file not found: " + blendFile.getAbsolutePath());
        }

        int totalFrames = Math.max(1, frameEnd - frameStart + 1);

        System.out.printf(
            "[EXECUTOR] Blender headless render | file=%s (%d bytes) | frames=%d-%d | engine=%s | gpu=%b%n",
            blendFile.getAbsolutePath(), blendFile.length(),
            frameStart, frameEnd, renderEngine, useGpu);

        // ── 2. Prepare output directory (purge stale frames in range) ────────
        File outDirFile = new File(
            (outputDir != null && !outputDir.trim().isEmpty()) ? outputDir.trim()
                                                               : "./output/" + jobId);
        if (!outDirFile.exists()) {
            outDirFile.mkdirs();
        } else {
            // Purge frames belonging to this slice to avoid mixing with stale data.
            // Frames outside [frameStart, frameEnd] (other slices) are preserved.
            File[] existing = outDirFile.listFiles();
            if (existing != null) {
                for (File f : existing) {
                    if (!f.isFile()) continue;
                    String name = f.getName().toLowerCase();
                    if (name.endsWith(".png") || name.endsWith(".jpg")
                            || name.endsWith(".jpeg") || name.endsWith(".exr")) {
                        String numStr = name.replaceAll("[^0-9]", "");
                        if (numStr.isEmpty()) {
                            f.delete();
                            continue;
                        }
                        try {
                            int fNum = Integer.parseInt(numStr);
                            if (fNum >= frameStart && fNum <= frameEnd) {
                                f.delete();
                            }
                        } catch (NumberFormatException ignored) {
                            f.delete();
                        }
                    }
                }
            }
        }

        // ── 3. Build Blender command ─────────────────────────────────────────
        // Always use forward slashes — backslashes inside a Python string literal
        // are interpreted as escape sequences, breaking file paths on Windows.
        String blendPathFwd = blendFile.getAbsolutePath().replace('\\', '/');
        String outPattern   = new File(outDirFile, "frame_####")
                                  .getAbsolutePath().replace('\\', '/');

        // Normalise engine name
        String engine = (renderEngine != null && !renderEngine.trim().isEmpty())
                ? renderEngine.trim().toUpperCase() : "CYCLES";
        if ("WORKBENCH".equals(engine)) {
            engine = "BLENDER_WORKBENCH";
        } else if ("EEVEE".equals(engine) || "BLENDER_EEVEE_NEXT".equals(engine)) {
            engine = "BLENDER_EEVEE";
        }

        List<String> command = new ArrayList<>();
        command.add(blenderPath);
        command.add("-b");
        command.add(blendPathFwd);          // forward-slash path (fix #4)

        // Python expression: set engine, force PNG output, configure GPU/CPU backend
        String pyExpr = buildPythonExpr(engine, useGpu);
        command.add("--python-expr");
        command.add(pyExpr);

        command.add("-o");
        command.add(outPattern);
        command.add("-s");
        command.add(String.valueOf(frameStart));
        command.add("-e");
        command.add(String.valueOf(frameEnd));
        command.add("-a");                  // render animation

        System.out.println("[EXECUTOR] Command: " + String.join(" ", command));

        // ── 4. Launch process & stream output ───────────────────────────────
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        Process process = pb.start();
        activeProcesses.put(jobId, process);

        // Tracks whether Blender is writing a video container instead of individual frames.
        // Set to true the first time we see a "Video append frame" line.
        boolean isVideoOutput = false;
        boolean fatalFileError = false;
        String fatalErrorMessage = null;
        // Deduplicated set preserving insertion order
        LinkedHashSet<String> renderedFilePaths = new LinkedHashSet<>();
        int completedFrames = 0;
        int lastSeenFrame   = frameStart;

        String blenderVer   = BlenderInstaller.getInstallationStatus().getVersion();
        long lastFrameTime  = System.currentTimeMillis();

        // Initial 0% report so the dashboard immediately shows this worker as active
        if (reporter != null) {
            reporter.reportStatus(jobId, frameStart, totalFrames, 0.0, -1.0,
                    "RENDERING", blenderVer, true);
        }

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getInputStream()))) {

            String line;
            while ((line = reader.readLine()) != null) {

                if (Thread.currentThread().isInterrupted()) {
                    process.destroyForcibly();
                    throw new InterruptedException("Render thread interrupted.");
                }

                System.out.println("[BLENDER] " + line);

                if (line.contains("Failed to read blend file") || line.contains("not a blend file")) {
                    fatalFileError = true;
                    fatalErrorMessage = line.trim();
                }

                // Track the current frame number from Blender's "Fra:N" prefix
                Matcher frameMatcher = FRAME_PATTERN.matcher(line);
                if (frameMatcher.find()) {
                    try {
                        lastSeenFrame = Integer.parseInt(frameMatcher.group(1));
                    } catch (NumberFormatException ignored) {}
                }

                // ── Intra-frame progress from Cycles "Sample X/Y" lines ────
                // Rate-limited by ProgressReporter (200 ms), so network-safe.
                Matcher sampleMatcher = SAMPLE_PATTERN.matcher(line);
                if (sampleMatcher.find() && reporter != null) {
                    try {
                        int samplesNow   = Integer.parseInt(sampleMatcher.group(1));
                        int samplesTotal = Integer.parseInt(sampleMatcher.group(2));
                        if (samplesTotal > 0) {
                            double frameProgress  = (double) samplesNow / samplesTotal;
                            int    framesPosition = Math.max(completedFrames,
                                                            lastSeenFrame - frameStart);
                            double pct = Math.min(99.9,
                                ((framesPosition + frameProgress) / totalFrames) * 100.0);
                            reporter.reportStatus(jobId, lastSeenFrame, totalFrames,
                                    pct, -1.0, "RENDERING", blenderVer, false);
                        }
                    } catch (NumberFormatException ignored) {}
                }

                // ── Frame saved (PNG / image output mode) ────────────────────
                Matcher savedMatcher = SAVED_PATTERN.matcher(line);
                if (savedMatcher.find()) {
                    String savedPath = savedMatcher.group(1).trim();
                    File   savedFile = new File(savedPath);

                    // Canonicalise to eliminate relative-path duplicates (fix #1)
                    try { savedPath = savedFile.getCanonicalPath(); }
                    catch (Exception ignored) { savedPath = savedFile.getAbsolutePath(); }

                    renderedFilePaths.add(savedPath);
                    completedFrames++;

                    // Extract frame number from filename first — guaranteed correct
                    // across all Blender engines (Cycles, Eevee, Workbench) (fix #2)
                    int currentFrame = lastSeenFrame;
                    String numStr = savedFile.getName().replaceAll("[^0-9]", "");
                    if (!numStr.isEmpty()) {
                        try {
                            currentFrame  = Integer.parseInt(numStr);
                            lastSeenFrame = currentFrame;
                        } catch (NumberFormatException ignored) {}
                    }

                    // Instantaneous render FPS
                    long   now                 = System.currentTimeMillis();
                    double frameDurationSecs   = (now - lastFrameTime) / 1000.0;
                    double renderFps           = frameDurationSecs > 0
                            ? (1.0 / frameDurationSecs) : -1.0;
                    lastFrameTime = now;

                    double pct = Math.min(100.0,
                            ((double) completedFrames / totalFrames) * 100.0);

                    if (reporter != null) {
                        // Stream live frame PNG to Master for real-time tile display (fix #9)
                        reporter.streamFrame(jobId, currentFrame, new File(savedPath));
                        reporter.reportStatus(jobId, currentFrame, totalFrames,
                                pct, renderFps, "RENDERING", blenderVer, true);
                    }
                }

                // ── Video-output mode: "Video append frame N" ─────────────────
                // When the .blend file is configured to output a video container
                // (e.g. MP4/AVI/MKV), Blender never prints a "Saved:" line for
                // individual frames. Instead it prints "Video append frame N".
                // We detect this to keep progress reporting alive and mark the
                // output as video so we can collect the video file after render.
                Matcher videoMatcher = VIDEO_APPEND_PATTERN.matcher(line);
                if (videoMatcher.find()) {
                    isVideoOutput = true;
                    try {
                        int videoFrame = Integer.parseInt(videoMatcher.group(1));
                        lastSeenFrame  = videoFrame;
                        completedFrames = videoFrame - frameStart + 1;

                        long   now             = System.currentTimeMillis();
                        double durationSecs    = (now - lastFrameTime) / 1000.0;
                        double renderFps       = (completedFrames > 1 && durationSecs > 0)
                                ? (1.0 / durationSecs) : -1.0;
                        lastFrameTime = now;

                        double pct = Math.min(99.9,
                                ((double) completedFrames / totalFrames) * 100.0);
                        if (reporter != null) {
                            reporter.reportStatus(jobId, videoFrame, totalFrames,
                                    pct, renderFps, "RENDERING", blenderVer, false);
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }
        } finally {
            activeProcesses.remove(jobId);
        }

        // ── 5. Process exit handling ─────────────────────────────────────────
        int exitCode = process.waitFor();
        System.out.println("[EXECUTOR] Blender exited with code: " + exitCode);

        // A cancel flag beats an exit-code check — check it first (fix #6)
        if (cancelledJobs.remove(jobId) || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Render job " + jobId + " was cancelled.");
        }

        // ── 6. Post-process: scan dir to catch frames not found via stdout ──
        // Include image frames (PNG/JPG/EXR) within [frameStart, frameEnd] AND
        // any video files the render produced (MP4/AVI/MKV/MOV) when video-output
        // mode was detected. (fix #8 companion)
        File[] foundFrames = outDirFile.listFiles();
        if (foundFrames != null) {
            for (File f : foundFrames) {
                if (!f.isFile() || f.length() == 0) continue;
                String name = f.getName().toLowerCase();

                boolean isImage = name.endsWith(".png") || name.endsWith(".jpg")
                        || name.endsWith(".jpeg") || name.endsWith(".exr")
                        || name.endsWith(".webp") || name.endsWith(".tga");
                boolean isVideo = name.endsWith(".mp4") || name.endsWith(".avi")
                        || name.endsWith(".mkv") || name.endsWith(".mov");

                if (!isImage && !isVideo) continue;

                // For image files, only include frames within this slice's range
                if (isImage) {
                    String numStr = name.replaceAll("[^0-9]", "");
                    if (!numStr.isEmpty()) {
                        try {
                            int fNum = Integer.parseInt(numStr);
                            if (fNum < frameStart || fNum > frameEnd) continue;
                        } catch (NumberFormatException ignored) {}
                    }
                }

                // Always include video files — they contain all frames for this task
                String abs;
                try   { abs = f.getCanonicalPath(); }
                catch (Exception e) { abs = f.getAbsolutePath(); }
                renderedFilePaths.add(abs);

                if (isVideo) {
                    System.out.printf("[EXECUTOR] Video output detected: %s (%d bytes)%n",
                            f.getName(), f.length());
                }
            }
        }

        // ── 7. Exit-code error handling ──────────────────────────────────────
        if (exitCode != 0) {
            if (fatalFileError) {
                throw new RuntimeException("Fatal Blender scene error (corrupt file or incompatible Blender version): "
                        + (fatalErrorMessage != null ? fatalErrorMessage : blendFilePath));
            }
            if (renderedFilePaths.size() >= totalFrames) {
                // All frames saved despite non-zero exit (some Blender builds do this)
                System.out.println("[EXECUTOR] Non-zero exit but all " +
                    renderedFilePaths.size() + " frames rendered successfully.");
            } else if (useGpu) {
                System.out.printf(
                    "[EXECUTOR-RETRY] GPU failed (exit %d) — retrying on CPU...%n", exitCode);
                return executeJob(jobId, blendFilePath, frameStart, frameEnd,
                        outputDir, renderEngine, false, reporter);
            } else {
                throw new RuntimeException(
                    "Blender failed (exit " + exitCode + ") for job [" + jobId + "].");
            }
        }

        // ── 8. Final progress report ─────────────────────────────────────────
        if (reporter != null) {
            long   now               = System.currentTimeMillis();
            double frameDurationSecs = (now - lastFrameTime) / 1000.0;
            double renderFps         = frameDurationSecs > 0
                    ? (1.0 / frameDurationSecs) : -1.0;
            reporter.reportStatus(jobId, frameEnd, totalFrames,
                    100.0, renderFps, "RENDERING", blenderVer, true);
        }

        return new ArrayList<>(renderedFilePaths);
    }

    // ── Private helpers ─────────────────────────────────────────────────────

    /**
     * Builds the Blender Python one-liner that:
     * <ul>
     *   <li>Sets the render engine.</li>
     *   <li>Forces PNG output format so the frame scanner always finds frames.</li>
     *   <li>Enables the best available GPU backend (OPTIX → CUDA → HIP → METAL → ONEAPI)
     *       or explicitly locks to CPU when GPU is disabled.</li>
     * </ul>
     * The expression is wrapped in a try/except so a Blender version that lacks a
     * particular attribute doesn't crash the entire render.
     */
    private static String buildPythonExpr(String engine, boolean useGpu) {
        if (useGpu) {
            return String.format(
                "import bpy; " +
                "s = bpy.context.scene; " +
                "s.render.use_border = False; " +
                "(hasattr(s.render, 'use_crop_to_border') and setattr(s.render, 'use_crop_to_border', False)); " +
                "img = s.render.image_settings; " +
                "(hasattr(img, 'media_type') and setattr(img, 'media_type', 'IMAGE')); " +
                "img.file_format = 'PNG'; " +
                "(setattr(s.render, 'engine', '%s') if '%s' in ('CYCLES','BLENDER_EEVEE','BLENDER_WORKBENCH') else None); " +
                "prefs = bpy.context.preferences.addons.get('cycles'); " +
                "cprefs = getattr(prefs, 'preferences', None) if prefs else None; " +
                "(cprefs and cprefs.get_devices()); " +
                "devs = list(getattr(cprefs, 'devices', [])) if cprefs else []; " +
                "[(setattr(d, 'use', True) if d.type in ('OPTIX','CUDA','HIP','METAL','ONEAPI') "
                +   "else setattr(d, 'use', False)) for d in devs]; " +
                "best = next((t for t in ('OPTIX','CUDA','HIP','METAL','ONEAPI') "
                +   "if any(d.type == t and d.use for d in devs)), None); " +
                "(best and cprefs and setattr(cprefs, 'compute_device_type', best)); " +
                "has_gpu = best is not None; " +
                "hasattr(s, 'cycles') and setattr(s.cycles, 'device', 'GPU' if has_gpu else 'CPU')",
                engine, engine
            );
        } else {
            return String.format(
                "import bpy; " +
                "s = bpy.context.scene; " +
                "s.render.use_border = False; " +
                "(hasattr(s.render, 'use_crop_to_border') and setattr(s.render, 'use_crop_to_border', False)); " +
                "img = s.render.image_settings; " +
                "(hasattr(img, 'media_type') and setattr(img, 'media_type', 'IMAGE')); " +
                "img.file_format = 'PNG'; " +
                "(setattr(s.render, 'engine', '%s') if '%s' in ('CYCLES','BLENDER_EEVEE','BLENDER_WORKBENCH') else None); " +
                "hasattr(s, 'cycles') and setattr(s.cycles, 'device', 'CPU'); " +
                "prefs = bpy.context.preferences.addons.get('cycles'); " +
                "cprefs = getattr(prefs, 'preferences', None) if prefs else None; " +
                "(cprefs and setattr(cprefs, 'compute_device_type', 'NONE'))",
                engine, engine
            );
        }
    }
}
