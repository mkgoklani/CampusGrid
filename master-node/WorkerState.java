import java.io.ObjectOutputStream;
import java.net.Socket;
import com.campusgrid.core.*;


/**
 * CAMPUS GRID - WORKER STATE
 * 
 * Represents the current state and telemetry of a single distributed worker node.
 * This class uses synchronized getter and setter methods to guarantee thread safety,
 * ensuring that updates from connection handlers, heartbeats, and telemetry CLI daemons
 * are visible and consistent across all execution threads.
 */
public class WorkerState {
    
    private final String workerId;
    private final String ipAddress;
    private final Socket socket;
    private final ObjectOutputStream outStream;
    
    // Telemetry and Status fields (Updated concurrently)
    private WorkerStatus status;
    private int cpuTemperature;
    private double cpuUsagePercent;
    private double ramUsagePercent;
    private String currentJobId;
    private String currentTaskId;
    private String assignedFrameRange;
    private double currentRenderProgress;
    private int currentRenderFrame;
    private int totalRenderFrames;
    private long lastHeartbeatTimestamp;

    // Platform & Hardware Environment
    private String osName = "Unknown OS";
    private String cpuModel = "Unknown CPU";
    private String cpuArch = "Unknown Arch";
    private String gpuModel = "Unknown GPU";
    private String gpuComputeType = "NONE";
    private boolean gpuAvailable = false;
    private boolean useGpu = true;
    private boolean blenderInstalled = false;
    private String blenderVersion = "Unknown";
    private double installProgress = -1.0; // -1 if not installing, 0-100% when installing
    private String installMsg = null;
    private boolean taskAssignmentEnabled = true;
    private String agentVersion = "1.0.0";
    private int agentBuildNumber = 100;
    private int peerPort = 0;
    private boolean hasBlenderArchive = false;

    // Advanced Telemetry & Hardware Profiling
    private long totalRamMB = 0;
    private long freeRamMB = 0;
    private int cpuCores = 0;
    private int cpuThreads = 0;
    private long networkLatencyMs = 0;

    // Historical Reliability & Predictive Profiling
    private int evictionCount = 0;
    private long lastEvictionTimestamp = 0;
    private int completedTasksCount = 0;
    private int failedTasksCount = 0;
    private long historicalTotalRenderDurationMs = 0;
    private int historicalFramesRendered = 0;
    private double averageMsPerFrame = 0.0;
    private long lastTaskDurationMs = 0;
    private double predictiveScore = 1.0;


    /**
     * Constructs a new WorkerState.
     * 
     * @param workerId Unique identifier of the worker node.
     * @param ipAddress Net IP address of the worker.
     * @param socket The active network TCP socket.
     * @param outStream The output stream to send serialized payloads.
     */
    public WorkerState(String workerId, String ipAddress, Socket socket, ObjectOutputStream outStream) {
        this.workerId = workerId;
        this.ipAddress = ipAddress;
        this.socket = socket;
        this.outStream = outStream;
        this.status = WorkerStatus.IDLE;
        this.lastHeartbeatTimestamp = System.currentTimeMillis();
    }

    public String getWorkerId() {
        return workerId;
    }

    public String getIpAddress() {
        return ipAddress;
    }

    public synchronized Socket getSocket() {
        return socket;
    }

    public synchronized ObjectOutputStream getOutStream() {
        return outStream;
    }

    public synchronized WorkerStatus getStatus() {
        return status;
    }

    public synchronized void setStatus(WorkerStatus status) {
        this.status = status;
    }

    public synchronized int getCpuTemperature() {
        return cpuTemperature;
    }

    public synchronized void setCpuTemperature(int cpuTemperature) {
        this.cpuTemperature = cpuTemperature;
    }

    public synchronized double getCpuUsagePercent() {
        return cpuUsagePercent;
    }

    public synchronized void setCpuUsagePercent(double cpuUsagePercent) {
        this.cpuUsagePercent = cpuUsagePercent;
    }

    public synchronized double getRamUsagePercent() {
        return ramUsagePercent;
    }

    public synchronized void setRamUsagePercent(double ramUsagePercent) {
        this.ramUsagePercent = ramUsagePercent;
    }

    public synchronized String getCurrentJobId() {
        return currentJobId;
    }

    public synchronized void setCurrentJobId(String currentJobId) {
        this.currentJobId = currentJobId;
    }

    public synchronized String getCurrentTaskId() {
        return currentTaskId;
    }

    public synchronized void setCurrentTaskId(String currentTaskId) {
        this.currentTaskId = currentTaskId;
    }

    public synchronized String getAssignedFrameRange() {
        return assignedFrameRange;
    }

    public synchronized void setAssignedFrameRange(String assignedFrameRange) {
        this.assignedFrameRange = assignedFrameRange;
    }

    public synchronized double getCurrentRenderProgress() {
        return currentRenderProgress;
    }

    public synchronized void setCurrentRenderProgress(double currentRenderProgress) {
        this.currentRenderProgress = currentRenderProgress;
    }

    public synchronized int getCurrentRenderFrame() {
        return currentRenderFrame;
    }

    public synchronized void setCurrentRenderFrame(int currentRenderFrame) {
        this.currentRenderFrame = currentRenderFrame;
    }

    public synchronized int getTotalRenderFrames() {
        return totalRenderFrames;
    }

    public synchronized void setTotalRenderFrames(int totalRenderFrames) {
        this.totalRenderFrames = totalRenderFrames;
    }

    public synchronized long getLastHeartbeatTimestamp() {
        return lastHeartbeatTimestamp;
    }

    public synchronized void setLastHeartbeatTimestamp(long lastHeartbeatTimestamp) {
        this.lastHeartbeatTimestamp = lastHeartbeatTimestamp;
    }

    public synchronized String getOsName() {
        return osName;
    }

    public synchronized void setOsName(String osName) {
        this.osName = osName;
    }

    public synchronized boolean isBlenderInstalled() {
        return blenderInstalled;
    }

    public synchronized void setBlenderInstalled(boolean blenderInstalled) {
        this.blenderInstalled = blenderInstalled;
    }

    public synchronized String getBlenderVersion() {
        return blenderVersion;
    }

    public synchronized void setBlenderVersion(String blenderVersion) {
        this.blenderVersion = blenderVersion;
    }

    public synchronized double getInstallProgress() {
        return installProgress;
    }

    public synchronized void setInstallProgress(double installProgress) {
        this.installProgress = installProgress;
    }

    public synchronized boolean isTaskAssignmentEnabled() {
        return taskAssignmentEnabled;
    }

    public synchronized void setTaskAssignmentEnabled(boolean taskAssignmentEnabled) {
        this.taskAssignmentEnabled = taskAssignmentEnabled;
    }

    public synchronized String getInstallMsg() {
        return installMsg;
    }

    public synchronized void setInstallMsg(String installMsg) {
        this.installMsg = installMsg;
    }

    public synchronized int getPeerPort() {
        return peerPort;
    }

    public synchronized void setPeerPort(int peerPort) {
        this.peerPort = peerPort;
    }

    public synchronized boolean hasBlenderArchive() {
        return hasBlenderArchive;
    }

    public synchronized void setHasBlenderArchive(boolean hasBlenderArchive) {
        this.hasBlenderArchive = hasBlenderArchive;
    }

    public synchronized String getCpuModel() {
        return cpuModel;
    }

    public synchronized void setCpuModel(String cpuModel) {
        if (cpuModel != null && !cpuModel.trim().isEmpty()) {
            this.cpuModel = cpuModel.trim();
        }
    }

    public synchronized String getCpuArch() {
        return cpuArch;
    }

    public synchronized void setCpuArch(String cpuArch) {
        if (cpuArch != null && !cpuArch.trim().isEmpty()) {
            this.cpuArch = cpuArch.trim();
        }
    }

    public synchronized String getGpuModel() {
        return gpuModel;
    }

    public synchronized void setGpuModel(String gpuModel) {
        if (gpuModel != null && !gpuModel.trim().isEmpty()) {
            this.gpuModel = gpuModel.trim();
        }
    }

    public synchronized String getGpuComputeType() {
        return gpuComputeType;
    }

    public synchronized void setGpuComputeType(String gpuComputeType) {
        if (gpuComputeType != null && !gpuComputeType.trim().isEmpty()) {
            this.gpuComputeType = gpuComputeType.trim();
        }
    }

    public synchronized boolean isGpuAvailable() {
        return gpuAvailable;
    }

    public synchronized void setGpuAvailable(boolean gpuAvailable) {
        this.gpuAvailable = gpuAvailable;
    }

    public synchronized boolean isUseGpu() {
        return useGpu;
    }

    public synchronized void setUseGpu(boolean useGpu) {
        this.useGpu = useGpu;
    }

    public synchronized String getAgentVersion() {
        return agentVersion != null ? agentVersion : "1.0.0";
    }

    public synchronized void setAgentVersion(String agentVersion) {
        if (agentVersion != null && !agentVersion.trim().isEmpty()) {
            this.agentVersion = agentVersion.trim();
        }
    }

    public synchronized int getAgentBuildNumber() {
        return agentBuildNumber;
    }

    public synchronized void setAgentBuildNumber(int agentBuildNumber) {
        this.agentBuildNumber = agentBuildNumber;
    }

    public synchronized long getTotalRamMB() { return totalRamMB; }
    public synchronized void setTotalRamMB(long totalRamMB) { this.totalRamMB = totalRamMB; }

    public synchronized long getFreeRamMB() { return freeRamMB; }
    public synchronized void setFreeRamMB(long freeRamMB) { this.freeRamMB = freeRamMB; }

    public synchronized int getCpuCores() { return cpuCores; }
    public synchronized void setCpuCores(int cpuCores) { this.cpuCores = cpuCores; }

    public synchronized int getCpuThreads() { return cpuThreads; }
    public synchronized void setCpuThreads(int cpuThreads) { this.cpuThreads = cpuThreads; }

    public synchronized long getNetworkLatencyMs() { return networkLatencyMs; }
    public synchronized void setNetworkLatencyMs(long networkLatencyMs) { this.networkLatencyMs = networkLatencyMs; }

    public synchronized int getEvictionCount() { return evictionCount; }
    public synchronized void setEvictionCount(int evictionCount) { this.evictionCount = evictionCount; }
    public synchronized void incrementEvictionCount() {
        this.evictionCount++;
        this.lastEvictionTimestamp = System.currentTimeMillis();
    }

    public synchronized long getLastEvictionTimestamp() { return lastEvictionTimestamp; }
    public synchronized void setLastEvictionTimestamp(long lastEvictionTimestamp) { this.lastEvictionTimestamp = lastEvictionTimestamp; }

    public synchronized int getCompletedTasksCount() { return completedTasksCount; }
    public synchronized void setCompletedTasksCount(int completedTasksCount) { this.completedTasksCount = completedTasksCount; }

    public synchronized int getFailedTasksCount() { return failedTasksCount; }
    public synchronized void setFailedTasksCount(int failedTasksCount) { this.failedTasksCount = failedTasksCount; }

    public synchronized long getHistoricalTotalRenderDurationMs() { return historicalTotalRenderDurationMs; }
    public synchronized void setHistoricalTotalRenderDurationMs(long dur) { this.historicalTotalRenderDurationMs = dur; }

    public synchronized int getHistoricalFramesRendered() { return historicalFramesRendered; }
    public synchronized void setHistoricalFramesRendered(int frames) { this.historicalFramesRendered = frames; }

    public synchronized double getAverageMsPerFrame() { return averageMsPerFrame; }
    public synchronized void setAverageMsPerFrame(double avg) { this.averageMsPerFrame = avg; }

    public synchronized long getLastTaskDurationMs() { return lastTaskDurationMs; }
    public synchronized void setLastTaskDurationMs(long dur) { this.lastTaskDurationMs = dur; }

    public synchronized double getPredictiveScore() { return predictiveScore; }
    public synchronized void setPredictiveScore(double score) { this.predictiveScore = score; }

    /**
     * Atomically records completion of a task and updates exponential moving-average rendering speed.
     */
    public synchronized void recordTaskResult(int frames, long durationMs, boolean success) {
        if (success) {
            this.completedTasksCount++;
            this.lastTaskDurationMs = durationMs;
            if (frames > 0 && durationMs > 0) {
                this.historicalFramesRendered += frames;
                this.historicalTotalRenderDurationMs += durationMs;
                double currentMsPerFrame = (double) durationMs / frames;
                if (this.averageMsPerFrame <= 0.0) {
                    this.averageMsPerFrame = currentMsPerFrame;
                } else {
                    // Exponential moving average: 70% historical, 30% recent
                    this.averageMsPerFrame = (this.averageMsPerFrame * 0.7) + (currentMsPerFrame * 0.3);
                }
            }
        } else {
            this.failedTasksCount++;
        }
    }

    @Override
    public synchronized String toString() {
        return String.format("WorkerState[ID=%s, Version=v%s(b%d), IP=%s, OS=%s, Arch=%s, CPU='%s', GPU='%s' (%s, UseGPU=%b), Blender=%s, Status=%s, Temp=%d°C, RAM=%.1f%%, Job=%s, Task=%s, Frames=%s]",
            workerId, agentVersion, agentBuildNumber, ipAddress, osName, cpuArch, cpuModel, gpuModel, gpuComputeType, useGpu, (blenderInstalled ? blenderVersion : "Not Installed"), status, cpuTemperature, ramUsagePercent, currentJobId, currentTaskId, assignedFrameRange);
    }
}
