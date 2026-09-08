package com.campusgrid.agent.network;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.PrintWriter;
import com.campusgrid.agent.os.LinuxTelemetry;
import com.campusgrid.agent.os.IdleDetector;

/**
 * Service responsible for sending periodic heartbeat signals to the Master node.
 * <p>
 * This service runs in its own background thread and uses the active ObjectOutputStream
 * owned by MasterConnection. It sends the text "HEARTBEAT | TEMP: <cpu_temp>" every 5 seconds.
 * It also checks the IdleDetector before every heartbeat to perform student activity eviction.
 * </p>
 */
public class HeartbeatService implements Runnable {

    private static final int HEARTBEAT_INTERVAL_MS = 5000;
    private static final int EVICTION_SLEEP_MS = 30000; // 30 seconds in milliseconds
    private static final int STARTUP_GRACE_PERIOD_MS = 60000; // 60 seconds (1 minute) startup grace period

    private final MasterConnection connection;
    private volatile boolean running = false;
    private Thread thread;

    /**
     * Constructs a HeartbeatService associated with the given MasterConnection.
     *
     * @param connection the MasterConnection containing the active socket.
     */
    public HeartbeatService(MasterConnection connection) {
        this.connection = connection;
    }

    /**
     * Starts the heartbeat background thread if it is not already running.
     * Prevents duplicate thread creation.
     */
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        thread = new Thread(this, "HeartbeatServiceThread");
        thread.start();
        System.out.println("[HEARTBEAT] Started");
    }

    /**
     * Stops the heartbeat background thread gracefully.
     * Safe to call multiple times.
     */
    public synchronized void stop() {
        if (!running) {
            return;
        }
        running = false;
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
        System.out.println("[HEARTBEAT] Stopped");
    }

    /**
     * Checks if the heartbeat service is currently running.
     *
     * @return true if the service is running, false otherwise.
     */
    public boolean isRunning() {
        return running;
    }

    @Override
    public void run() {
        long startTime = System.currentTimeMillis();

        while (running) {
            if (!connection.isConnected()) {
                System.out.println("[HEARTBEAT] Connection lost");
                stop();
                break;
            }

            long elapsedTime = System.currentTimeMillis() - startTime;
            boolean inGracePeriod = elapsedTime < STARTUP_GRACE_PERIOD_MS;

            if (inGracePeriod) {
                long remainingSec = (STARTUP_GRACE_PERIOD_MS - elapsedTime) / 1000;
            } else if (IdleDetector.isUserActive()) {
                System.out.println("[HEARTBEAT] User activity detected on host workstation.");
                try {
                    connection.sendObject("EVICTED");
                } catch (IOException e) {
                    System.out.println("[HEARTBEAT] Eviction notification failed: " + e.getMessage());
                }
            }

            // Call LinuxTelemetry & HardwareCollector to retrieve authentic hardware metrics dynamically before sending heartbeat
            int tempCelsius = LinuxTelemetry.getCpuTemperatureCelsius();
            double cpuLoad = LinuxTelemetry.getCpuLoadPercent();
            double ramUsage = LinuxTelemetry.getRamUsagePercent();
            long totalRamMB = com.campusgrid.agent.os.HardwareCollector.getTotalSystemRamMB();
            long freeRamMB = com.campusgrid.agent.os.HardwareCollector.getFreeSystemRamMB();
            int cpuCores = com.campusgrid.agent.os.HardwareCollector.getCpuPhysicalCores();
            int cpuThreads = com.campusgrid.agent.os.HardwareCollector.getCpuLogicalThreads();
            String osName = System.getProperty("os.name");
            String cpuModel = com.campusgrid.agent.os.HardwareCollector.getCpuModelName();
            String cpuArch = com.campusgrid.agent.os.HardwareCollector.getCpuArchitecture();
            String gpuModel = com.campusgrid.agent.os.HardwareCollector.getGpuModelName();
            String gpuCompute = com.campusgrid.agent.os.HardwareCollector.getGpuComputeType();
            boolean gpuAvail = com.campusgrid.agent.os.HardwareCollector.isGpuAvailable();
            boolean useGpu = PayloadListener.useGpu;
            String agentVer = com.campusgrid.agent.Agent.CURRENT_VERSION;
            int agentBuild = com.campusgrid.agent.Agent.CURRENT_BUILD;
            String blenderVer = com.campusgrid.agent.blender.BlenderInstaller.getInstallationStatus().getVersion();
            double installProgress = com.campusgrid.agent.blender.BlenderInstaller.currentInstallProgress;
            String progressSuffix = installProgress >= 0 ? String.format(" | PROGRESS: %.1f%%", installProgress) : "";

            int peerPort = com.campusgrid.agent.network.AgentPeerServer.getPort();
            boolean hasArchive = com.campusgrid.agent.network.AgentPeerServer.hasCachedArchive();

            // Send authentic telemetry heartbeat to Master node
            try {
                connection.sendObject(String.format(
                    "HEARTBEAT | AGENT_VERSION: %s | AGENT_BUILD: %d | TEMP: %d°C | CPU: %.1f%% | RAM: %.1f%% | RAM_TOTAL_MB: %d | RAM_FREE_MB: %d | CPU_CORES: %d | CPU_THREADS: %d | OS: %s | CPU_MODEL: %s | ARCH: %s | GPU: %s | GPUTYPE: %s | GPU_AVAIL: %b | USEGPU: %b | BLENDER: %s | PEER_PORT: %d | HAS_ARCHIVE: %b%s",
                    agentVer, agentBuild, tempCelsius, cpuLoad, ramUsage, totalRamMB, freeRamMB, cpuCores, cpuThreads, osName, cpuModel, cpuArch, gpuModel, gpuCompute, gpuAvail, useGpu, blenderVer, peerPort, hasArchive, progressSuffix));
            } catch (IOException e) {
                System.out.println("[HEARTBEAT] Connection lost: " + e.getMessage());
                connection.disconnect();
                break;
            }

            System.out.printf("[HEARTBEAT] Sent (Agent: v%s-b%d, Temp: %d°C, CPU: %.1f%%, RAM: %.1f%% [%dMB free/%dMB], OS: %s, Arch: %s, CPU: %dC/%dT '%s', GPU: %s [%s, Active: %b], Blender: %s, PeerPort: %d, Seeder: %b)\n",
                agentVer, agentBuild, tempCelsius, cpuLoad, ramUsage, freeRamMB, totalRamMB, osName, cpuArch, cpuCores, cpuThreads, cpuModel, gpuModel, gpuCompute, useGpu, blenderVer, peerPort, hasArchive);

            try {
                Thread.sleep(HEARTBEAT_INTERVAL_MS);
            } catch (InterruptedException e) {
                // Restore interrupted status and stop running
                Thread.currentThread().interrupt();
                break;
            }
        }
    }
}
