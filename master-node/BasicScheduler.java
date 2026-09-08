import java.io.IOException;
import java.io.ObjectOutputStream;
import java.util.Comparator;
import java.util.List;
import com.campusgrid.core.*;


/**
 * CAMPUS GRID - NON-BLOCKING BASIC SCHEDULER
 * 
 * An asynchronous background engine that continuously polls the JobManager queue
 * and pairs pending frame-range sub-tasks with available (IDLE) worker nodes from
 * the WorkerRegistry.
 * 
 * Non-Blocking Design:
 * Unlike Phase 1 static CountDownLatch barriers, this scheduler operates in a continuous
 * non-blocking loop, allowing fast workers to complete tasks and receive new work immediately
 * without waiting for slower or throttled nodes.
 */
public class BasicScheduler implements Runnable {

    private static final int DEFAULT_POLL_INTERVAL_MS = 500;

    private final JobManager jobManager;
    private final WorkerRegistry workerRegistry;
    private final int pollIntervalMs;

    private volatile boolean running = false;
    private Thread schedulerThread;

    /**
     * Constructs a BasicScheduler with default 500ms polling intervals.
     *
     * @param jobManager The central JobManager managing active jobs.
     * @param workerRegistry The WorkerRegistry tracking connected nodes.
     */
    public BasicScheduler(JobManager jobManager, WorkerRegistry workerRegistry) {
        this(jobManager, workerRegistry, DEFAULT_POLL_INTERVAL_MS);
    }

    /**
     * Constructs a BasicScheduler with a customized polling interval.
     *
     * @param jobManager The central JobManager managing active jobs.
     * @param workerRegistry The WorkerRegistry tracking connected nodes.
     * @param pollIntervalMs The polling cycle delay in milliseconds.
     */
    public BasicScheduler(JobManager jobManager, WorkerRegistry workerRegistry, int pollIntervalMs) {
        this.jobManager = jobManager;
        this.workerRegistry = workerRegistry;
        this.pollIntervalMs = Math.max(100, pollIntervalMs);
    }

    /**
     * Starts the non-blocking scheduler loop in a dedicated background daemon thread.
     */
    public synchronized void start() {
        if (running) return;
        running = true;
        schedulerThread = new Thread(this, "BasicScheduler-Daemon");
        schedulerThread.setDaemon(true);
        schedulerThread.start();
        System.out.println("[SCHEDULER] Non-blocking scheduler loop started (Interval: " + pollIntervalMs + "ms).");
    }

    /**
     * Alias for start() to match standard scheduler loop lifecycle.
     */
    public void startSchedulerLoop() {
        start();
    }

    /**
     * Gracefully stops the scheduler background thread.
     */
    public synchronized void stop() {
        if (!running) return;
        running = false;
        if (schedulerThread != null) {
            schedulerThread.interrupt();
            schedulerThread = null;
        }
        System.out.println("[SCHEDULER] Scheduler loop stopped.");
    }

    public boolean isRunning() {
        return running;
    }

    /**
     * Reactively triggers an immediate scheduling cycle across available workers
     * without waiting for the periodic polling sleep interval.
     */
    public void triggerSchedule() {
        if (running) {
            dispatchExecutor.submit(this::schedulePendingTasks);
        }
    }

    @Override
    public void run() {
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                schedulePendingTasks();
                Thread.sleep(pollIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                System.err.println("[SCHEDULER-ERR] Exception in scheduling cycle: " + e.getMessage());
            }
        }
    }

    private final java.util.concurrent.ExecutorService dispatchExecutor = 
        java.util.concurrent.Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "Scheduler-DispatchWorker");
            t.setDaemon(true);
            return t;
        });

    /**
     * Core non-blocking dispatch logic.
     * Queries available idle nodes, fetches pending sub-tasks, and streams them concurrently in parallel.
     */
    private void schedulePendingTasks() {
        List<WorkerState> availableWorkers = workerRegistry.getAvailableWorkers();
        if (availableWorkers.isEmpty()) {
            return;
        }

        // Intelligent Multi-Factor Predictive Scheduling:
        // Prioritize highest capability, thermally safe, reliable nodes first
        availableWorkers.sort((w1, w2) -> {
            double score1 = IntelligentSchedulerEngine.calculateScore(w1);
            double score2 = IntelligentSchedulerEngine.calculateScore(w2);
            return Double.compare(score2, score1); // Highest capability node dispatched first
        });

        for (WorkerState worker : availableWorkers) {
            // Re-verify worker state in case a concurrent thread changed it
            if (worker.getStatus() != WorkerStatus.IDLE || worker.getSocket() == null || worker.getSocket().isClosed()) {
                continue;
            }

            // Fetch hardware-matched pending task from active job queue
            Job.SubTask task = jobManager.getNextPendingTaskForWorker(worker);
            if (task == null) {
                // If there are no regular pending tasks in queue, check if dynamic work redistribution is enabled
                Job activeJob = jobManager.getCurrentActiveJob();
                if (activeJob != null && activeJob.getStatus() == JobStatus.RUNNING && activeJob.isWorkStealingEnabled()) {
                    task = stealWorkForIdleWorker(worker);
                }
            }

            if (task == null) {
                // No pending tasks and no stealable workloads in this cycle for this worker
                continue;
            }

            // Atomically mark worker BUSY and bind task details in registry before launching async dispatch
            String workerId = worker.getWorkerId();
            String jobId = task.getJobId();
            String taskId = task.getTaskId();
            String frameRange = task.getFrameRange();

            workerRegistry.assignTaskToWorker(workerId, jobId, taskId, frameRange);
            task.setStatus(Job.SubTaskStatus.DISPATCHED);
            task.setAssignedWorkerId(workerId);
            task.setDispatchedTimestamp(System.currentTimeMillis());

            final Job.SubTask finalTask = task;
            // Dispatch payload asynchronously in parallel to avoid wire transmission bottlenecks
            dispatchExecutor.submit(() -> dispatchTaskToWorker(worker, finalTask));
        }
    }

    /**
     * Dynamic Work Redistribution (Straggler Mitigation):
     * When an idle worker has no tasks left, it identifies lagging active workers with remaining
     * frame ranges and splits the unfinished upper half to assign to this idle worker.
     * Truncates the victim's task boundary and alerts the victim worker so duplicate frames
     * are never executed.
     */
    private Job.SubTask stealWorkForIdleWorker(WorkerState idleWorker) {
        Job activeJob = jobManager.getCurrentActiveJob();
        if (activeJob == null || activeJob.getStatus() != JobStatus.RUNNING || activeJob.isAllFramesCovered()) {
            return null;
        }

        double idleScore = IntelligentSchedulerEngine.calculateScore(idleWorker);

        synchronized (activeJob) {
            Job.SubTask bestTaskToSteal = null;
            WorkerState bestBusyWorker = null;
            int maxRemainingFrames = 0;
            int bestEffectiveEnd = 0;
            int bestUnrenderedStart = 0;

            for (Job.SubTask runningTask : activeJob.getSubTasks()) {
                if (runningTask.getStatus() == Job.SubTaskStatus.DISPATCHED 
                    && runningTask.getAssignedWorkerId() != null 
                    && !runningTask.getAssignedWorkerId().equals(idleWorker.getWorkerId())) {
                    
                    WorkerState busyWorker = workerRegistry.getWorker(runningTask.getAssignedWorkerId());

                    // Calculate the highest un-stolen frame bound for this task
                    int effectiveEndFrame = runningTask.getEndFrame();
                    for (Job.SubTask existingSt : activeJob.getSubTasks()) {
                        if (existingSt.isStolen() && runningTask.getAssignedWorkerId().equals(existingSt.getStolenFromWorkerId())) {
                            if (existingSt.getStartFrame() <= effectiveEndFrame && existingSt.getStartFrame() > runningTask.getStartFrame()) {
                                effectiveEndFrame = Math.min(effectiveEndFrame, existingSt.getStartFrame() - 1);
                            }
                        }
                    }

                    int currentRenderedFrame = (busyWorker != null) ? busyWorker.getCurrentRenderFrame() : 0;
                    // If busy worker has completed/reported frame N (within range), the next unrendered frame is N + 1
                    int unrenderedStart = (currentRenderedFrame >= runningTask.getStartFrame() && currentRenderedFrame <= effectiveEndFrame)
                        ? (currentRenderedFrame + 1)
                        : runningTask.getStartFrame();
                    int remainingFrames = effectiveEndFrame - unrenderedStart + 1;

                    // Allow straggler stealing: if >= 2 frames remain, or if 1 frame remains and idle worker is faster
                    double busyScore = (busyWorker != null) ? IntelligentSchedulerEngine.calculateScore(busyWorker) : 1.0;
                    boolean canSteal = (remainingFrames >= 2 && effectiveEndFrame >= unrenderedStart)
                        || (remainingFrames == 1 && effectiveEndFrame >= unrenderedStart && idleScore > busyScore);

                    if (canSteal) {
                        if (remainingFrames > maxRemainingFrames) {
                            maxRemainingFrames = remainingFrames;
                            bestTaskToSteal = runningTask;
                            bestBusyWorker = busyWorker;
                            bestEffectiveEnd = effectiveEndFrame;
                            bestUnrenderedStart = unrenderedStart;
                        }
                    }
                }
            }

            if (bestTaskToSteal != null) {
                double busyScore = (bestBusyWorker != null) ? IntelligentSchedulerEngine.calculateScore(bestBusyWorker) : 1.0;
                int splitCount;
                if (maxRemainingFrames <= 1) {
                    // Speculative straggler execution for final tail frame
                    splitCount = 1;
                } else {
                    double stealRatio = idleScore / (idleScore + busyScore);
                    splitCount = Math.max(1, (int) Math.round(maxRemainingFrames * stealRatio));
                    if (splitCount >= maxRemainingFrames) {
                        splitCount = maxRemainingFrames - 1;
                    }
                }

                if (splitCount <= 0) {
                    return null;
                }

                int splitStart = bestEffectiveEnd - splitCount + 1;
                int splitEnd = bestEffectiveEnd;

                if (splitStart > splitEnd || (splitStart < bestUnrenderedStart)) {
                    return null;
                }

                // Truncate the victim's task boundary so it does NOT render the stolen frames!
                int victimNewEnd = splitStart - 1;
                if (victimNewEnd >= bestTaskToSteal.getStartFrame()) {
                    bestTaskToSteal.setEndFrame(victimNewEnd);
                    if (bestBusyWorker != null) {
                        bestBusyWorker.setAssignedFrameRange(bestTaskToSteal.getFrameRange());
                    }
                }

                String stolenTaskId = String.format("%s_ST%03d", activeJob.getJobId(), activeJob.getSubTaskCount() + 1);
                String stolenRange = (splitStart == splitEnd) ? String.valueOf(splitStart) : (splitStart + "-" + splitEnd);

                Job.SubTask stolenTask = new Job.SubTask(stolenTaskId, activeJob.getJobId(), splitStart, splitEnd, stolenRange, activeJob.getWorkloadType(), bestTaskToSteal.getRenderEngine());
                stolenTask.setStolen(true);
                stolenTask.setStolenFromWorkerId(bestTaskToSteal.getAssignedWorkerId());
                stolenTask.setTaskData(bestTaskToSteal.getTaskData());
                stolenTask.setTaskPayloadBytes(bestTaskToSteal.getTaskPayloadBytes());
                stolenTask.setMetadata(bestTaskToSteal.getMetadata());

                activeJob.addStolenSubTask(stolenTask);
                // Poll from pendingSubTasks so it's ready for dispatching
                activeJob.pollPendingSubTask();

                // If the busy worker is currently rendering beyond its new truncated boundary,
                // notify it via CANCEL_TASK so it stops and flushes finished frames immediately
                if (bestBusyWorker != null && bestBusyWorker.getOutStream() != null) {
                    int cur = bestBusyWorker.getCurrentRenderFrame();
                    if (cur >= victimNewEnd && victimNewEnd >= bestTaskToSteal.getStartFrame()) {
                        try {
                            GridMessage cancelMsg = new GridMessage(MessageType.CANCEL_TASK, "MASTER_CONTROL_PLANE", activeJob.getJobId());
                            synchronized (bestBusyWorker.getOutStream()) {
                                bestBusyWorker.getOutStream().writeObject(cancelMsg);
                                bestBusyWorker.getOutStream().flush();
                                bestBusyWorker.getOutStream().reset();
                            }
                            System.out.printf("[SCHEDULER] ➔ Interrupted Worker [%s] at Frame %d to stop at truncated boundary %d!\n",
                                bestBusyWorker.getWorkerId(), cur, victimNewEnd);
                        } catch (Exception e) {
                            System.err.println("[SCHEDULER-WARN] Failed notifying victim worker of truncation: " + e.getMessage());
                        }
                    }
                }

                System.out.printf("[SCHEDULER] ⚡ Dynamic Work Redistribution: Idle Worker [%s] (score=%.1f) stole Frames %s from Worker [%s] (score=%.1f, victim truncated to %d)!\n",
                    idleWorker.getWorkerId(), idleScore, stolenRange, bestTaskToSteal.getAssignedWorkerId(), busyScore, victimNewEnd);

                return stolenTask;
            }
        }
        return null;
    }

    /**
     * Dispatches a single sub-task to the chosen worker over TCP ObjectOutputStream.
     */
    private void dispatchTaskToWorker(WorkerState worker, Job.SubTask task) {
        String workerId = worker.getWorkerId();
        String jobId = task.getJobId();
        String taskId = task.getTaskId();
        String frameRange = task.getFrameRange();

        Object taskData = task.getTaskPayloadBytes() != null ? task.getTaskPayloadBytes() : task.getTaskData();
        
        String masterIp = "127.0.0.1";
        try {
            if (worker.getSocket() != null && worker.getSocket().getLocalAddress() != null) {
                masterIp = worker.getSocket().getLocalAddress().getHostAddress();
            }
        } catch (Exception ignored) {}
        if ("127.0.0.1".equals(masterIp) || "0.0.0.0".equals(masterIp)) {
            try {
                masterIp = java.net.InetAddress.getLocalHost().getHostAddress();
            } catch (Exception ignored) {}
        }
        
        String blendHttpUrl = "http://" + masterIp + ":8081/download/blend?jobId=" + jobId;

        if (taskData instanceof byte[] b && b.length > 5_000_000) {
            taskData = blendHttpUrl;
        } else if (taskData instanceof String s && !s.startsWith("http")) {
            taskData = blendHttpUrl;
        }

        // Build protocol envelope with BlenderJobMetadata
        TaskAssignmentPayload payload = new TaskAssignmentPayload(
            jobId,
            taskId,
            task.getWorkloadType(),
            taskData,
            frameRange,
            task.getRenderEngine(),
            task.getMetadata()
        );

        GridMessage message = new GridMessage(
            MessageType.SUBMIT_TASK,
            "MASTER_CONTROL_PLANE",
            payload
        );

        // Transmit across wire
        ObjectOutputStream outStream = worker.getOutStream();
        if (outStream == null) {
            System.err.printf("[SCHEDULER-WARN] Worker [%s] has null outStream. Triggering recovery.\n", workerId);
            workerRegistry.handleWorkerFailure(workerId, jobManager);
            return;
        }

        try {
            synchronized (outStream) {
                outStream.writeObject(message);
                outStream.flush();
                outStream.reset(); // Prevent object stream memory leaks
            }

            System.out.printf("[SCHEDULER] ➔ Parallel Dispatched Task [%s] (Frames: %s) to Worker [%s] (Temp: %d°C)\n",
                taskId, frameRange, workerId, worker.getCpuTemperature());

        } catch (IOException e) {
            // Fault Tolerance: Worker dropped during dispatch
            System.err.printf("[SCHEDULER-WARN] ⚠ Failed to send Task [%s] to Worker [%s]: %s\n",
                taskId, workerId, e.getMessage());

            // Handle worker failure and re-queue task immediately for another worker
            workerRegistry.handleWorkerFailure(workerId, jobManager);
        }
    }
}
