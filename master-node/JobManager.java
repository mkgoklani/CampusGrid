import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.nio.file.Path;
import java.nio.file.Paths;
import com.campusgrid.core.*;


/**
 * CAMPUS GRID - ASYNCHRONOUS JOB MANAGER
 * 
 * Thread-safe orchestrator managing job lifecycles, frame-range task dispatch queues,
 * and distributed execution progress across the worker grid.
 */
public class JobManager {

    private final ConcurrentLinkedQueue<Job> pendingJobQueue = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, Job> jobRegistry = new ConcurrentHashMap<>();
    private volatile Job currentActiveJob = null;
    private volatile BenchmarkManager benchmarkManager = null;
    private volatile BasicScheduler scheduler = null;

    public void setBenchmarkManager(BenchmarkManager benchmarkManager) {
        this.benchmarkManager = benchmarkManager;
    }

    public BenchmarkManager getBenchmarkManager() {
        return benchmarkManager;
    }

    public void setScheduler(BasicScheduler scheduler) {
        this.scheduler = scheduler;
    }

    public BasicScheduler getScheduler() {
        return scheduler;
    }

    /**
     * Submits a new job to the manager. Slices into default frame slices (25 frames)
     * if not already partitioned, and stores in the job registry and pending queue.
     *
     * @param job The Job instance to submit.
     */
    public void submitJob(Job job) {
        submitJob(job, 25);
    }

    /**
     * Submits a new job and partitions it into specified frame ranges per sub-task.
     *
     * @param job The Job instance to submit.
     * @param framesPerTask Number of frames allocated per worker task.
     */
    public void submitJob(Job job, int framesPerTask) {
        if (job == null) return;

        if (job.getSubTaskCount() == 0) {
            job.sliceIntoFrameRanges(framesPerTask);
        }

        job.setStatus(JobStatus.QUEUED);
        jobRegistry.put(job.getJobId(), job);
        pendingJobQueue.add(job);
        System.out.println("[JOB-MANAGER] Enqueued job [" + job.getJobId() + "] with " + job.getSubTaskCount() + " sub-tasks.");
        if (scheduler != null) {
            scheduler.triggerSchedule();
        }
    }

    /**
     * Submits a new job partitioned adaptively by worker compute capabilities.
     * Slices into micro-chunks so faster nodes pull work continuously without waiting on stragglers.
     *
     * @param job The Job instance to submit.
     * @param activeWorkers The currently available worker nodes.
     */
    public void submitJobWithWorkers(Job job, List<WorkerState> activeWorkers) {
        if (job == null) return;

        if (activeWorkers != null && !activeWorkers.isEmpty()) {
            int numWorkers = activeWorkers.size();
            int totalFrames = job.getTotalFrames();
            // If totalFrames is large enough relative to worker count, chunk into micro-batches
            // so faster nodes pull work continuously without waiting on stragglers
            if (totalFrames > numWorkers * 2) {
                int chunkSize = Math.max(2, Math.min(10, (int) Math.ceil((double) totalFrames / (numWorkers * 3))));
                job.sliceIntoFrameRanges(chunkSize);
            } else {
                List<Integer> slices = ComputeCapabilityEngine.partitionFrames(job.getTotalFrames(), activeWorkers);
                job.sliceIntoCustomRanges(slices);
            }
            System.out.printf("[JOB-MANAGER] Sliced Job [%s] into %d capability-weighted sub-tasks.\n",
                job.getJobId(), job.getSubTaskCount());
        } else if (job.getSubTaskCount() == 0) {
            job.sliceIntoFrameRanges(25);
        }

        job.setStatus(JobStatus.QUEUED);
        jobRegistry.put(job.getJobId(), job);
        pendingJobQueue.add(job);
        System.out.println("[JOB-MANAGER] Enqueued job [" + job.getJobId() + "] with " + job.getSubTaskCount() + " sub-tasks.");
        if (scheduler != null) {
            scheduler.triggerSchedule();
        }
    }

    /**
     * Retrieves the next pending SubTask available across running and queued jobs.
     * Advances through the queued jobs automatically.
     *
     * @return Next available Job.SubTask, or null if no tasks are pending.
     */
    public synchronized Job.SubTask getNextPendingTask() {
        return getNextPendingTaskForWorker(null);
    }

    /**
     * Retrieves the next best hardware-matched SubTask for a specific worker node.
     *
     * @param worker The target worker node.
     * @return Hardware-matched SubTask if available, null otherwise.
     */
    public synchronized Job.SubTask getNextPendingTaskForWorker(WorkerState worker) {
        double workerScore = (worker != null) ? ComputeCapabilityEngine.calculateScore(worker) : 1.0;

        // 1. Check current active job for pending tasks
        if (currentActiveJob != null && currentActiveJob.getStatus() == JobStatus.RUNNING) {
            Job.SubTask task = currentActiveJob.pollBestSubTaskForWorker(workerScore);
            if (task != null) {
                task.setStatus(Job.SubTaskStatus.DISPATCHED);
                return task;
            }
        }

        // 2. If active job has no more pending tasks (or is done), advance to next queued job
        while (!pendingJobQueue.isEmpty()) {
            Job nextJob = pendingJobQueue.poll();
            if (nextJob != null && nextJob.getStatus() == JobStatus.QUEUED) {
                nextJob.setStatus(JobStatus.RUNNING);
                currentActiveJob = nextJob;
                System.out.println("[JOB-MANAGER] Switched active job to [" + nextJob.getJobId() + "]");

                Job.SubTask task = currentActiveJob.pollBestSubTaskForWorker(workerScore);
                if (task != null) {
                    task.setStatus(Job.SubTaskStatus.DISPATCHED);
                    return task;
                }
            }
        }

        return null;
    }

    /**
     * Updates sub-task execution status and marks the job COMPLETED when all sub-tasks finish.
     *
     * @param jobId The parent job identifier.
     * @param taskId The sub-task identifier.
     * @param completed true if task completed successfully, false if failed.
     */
    public void updateJobProgress(String jobId, String taskId, boolean completed) {
        updateJobProgress(jobId, taskId, completed, 0);
    }

    /**
     * Updates sub-task execution status and marks the job COMPLETED when all sub-tasks finish.
     *
     * @param jobId The parent job identifier.
     * @param taskId The sub-task identifier.
     * @param completed true if task completed successfully, false if failed.
     * @param durationMs Task execution duration in milliseconds.
     */
    public void updateJobProgress(String jobId, String taskId, boolean completed, long durationMs) {
        Job job = jobRegistry.get(jobId);
        if (job == null) return;

        if (completed) {
            boolean allDone = job.markSubTaskCompleted(taskId, durationMs);
            System.out.printf("[JOB-MANAGER] Job [%s] task [%s] COMPLETED in %s (Progress: %.1f%%)\n",
                jobId, taskId, Job.formatDuration(durationMs > 0 ? durationMs : 0), job.getProgressPercentage());

            if (allDone) {
                System.out.printf("[JOB-MANAGER] ★★★ Job [%s] FULLY COMPLETED in %s (Wall Clock) ★★★\n",
                    jobId, job.getFormattedWallClockDuration());
                if (currentActiveJob != null && currentActiveJob.getJobId().equals(jobId)) {
                    currentActiveJob = null;
                }

                // 1. Record authentic benchmark metrics
                if (benchmarkManager != null) {
                    try {
                        benchmarkManager.recordJobCompletion(job);
                    } catch (Exception e) {
                        System.err.println("[JOB-MANAGER-ERR] Failed recording benchmark metrics: " + e.getMessage());
                    }
                }

                // 2. Automatic Post-Processing & Video Compilation
                new Thread(() -> {
                    boolean cleanUp = false;
                    if (job.getParameters() != null && job.getParameters().containsKey("deleteFramesAfterStitch")) {
                        cleanUp = Boolean.parseBoolean(job.getParameters().get("deleteFramesAfterStitch").toString());
                    }
                    FrameStitcher stitcher = new FrameStitcher();
                    Path videoPath = stitcher.processJobOutput(jobId, job.getTotalFrames(), 30, cleanUp);
                    if (videoPath != null) {
                        job.setCompiledVideoUrl("/output/" + jobId + "/" + videoPath.getFileName());
                    }
                }, "FrameStitcher-" + jobId).start();
            }
        } else {
            // Task failed - requeue for retry up to 3 times
            for (Job.SubTask task : job.getSubTasks()) {
                if (task.getTaskId().equals(taskId)) {
                    int nextAttempt = task.getRetryCount() + 1;
                    if (nextAttempt <= 3) {
                        System.out.printf("[JOB-MANAGER-WARN] Task [%s] failed (Attempt %d/3). Re-queuing for retry...\n",
                            taskId, nextAttempt);
                        job.requeueSubTask(task);
                    } else {
                        task.incrementRetryCount();
                        System.out.printf("[JOB-MANAGER-ERR] ❌ Task [%s] failed permanently after %d retries. Halting job.\n",
                            taskId, task.getRetryCount());
                        task.setStatus(Job.SubTaskStatus.FAILED);
                        job.setStatus(JobStatus.FAILED);
                    }
                    break;
                }
            }
        }
        if (scheduler != null) {
            scheduler.triggerSchedule();
        }
    }

    /**
     * Cancels an active or queued job and cascades the CANCEL_TASK signal
     * to all active workers currently processing slices of this job.
     *
     * @param jobId Identifier of the job to cancel.
     * @param workerRegistry The WorkerRegistry to find active nodes and transmit cancellation frames.
     */
    public void cancelJob(String jobId, WorkerRegistry workerRegistry) {
        Job job = jobRegistry.get(jobId);
        if (job != null) {
            job.setStatus(JobStatus.CANCELLED);
            pendingJobQueue.remove(job);
            if (currentActiveJob != null && currentActiveJob.getJobId().equals(jobId)) {
                currentActiveJob = null;
            }
            System.out.println("[JOB-MANAGER] Job [" + jobId + "] CANCELLED by operator.");

            // Cascade cancellation to all active workers assigned to this job
            if (workerRegistry != null) {
                GridMessage cancelEnvelope = new GridMessage(
                    MessageType.CANCEL_TASK,
                    "MASTER_CONTROL_PLANE",
                    jobId
                );

                for (WorkerState worker : workerRegistry.getAllWorkers()) {
                    String assignedJob;
                    String assignedTask;
                    synchronized (worker) {
                        assignedJob = worker.getCurrentJobId();
                        assignedTask = worker.getCurrentTaskId();
                    }

                    if (jobId.equals(assignedJob)) {
                        System.out.printf("[JOB-MANAGER] ➔ Cascading CANCEL_TASK to Worker [%s] (Task: %s)...\n",
                            worker.getWorkerId(), assignedTask);

                        try {
                            java.io.ObjectOutputStream out = worker.getOutStream();
                            if (out != null) {
                                synchronized (out) {
                                    out.writeObject(cancelEnvelope);
                                    out.flush();
                                    out.reset();
                                }
                            }
                        } catch (java.io.IOException e) {
                            System.err.printf("[JOB-MANAGER-WARN] Failed sending cancel to Worker [%s]: %s\n",
                                worker.getWorkerId(), e.getMessage());
                        } finally {
                            // Free worker back to IDLE
                            synchronized (worker) {
                                if (worker.getStatus() == WorkerStatus.BUSY) {
                                    worker.setStatus(WorkerStatus.IDLE);
                                }
                                worker.setCurrentJobId(null);
                                worker.setCurrentTaskId(null);
                                worker.setAssignedFrameRange(null);
                            }
                        }
                    }
                }

                // Wait for the Agent to transmit & unzip rendered frames before stitching.
                // We poll every 2s for up to 30s — frames arrive asynchronously via RenderResult zip.
                new Thread(() -> {
                    try {
                        Path jobOutputDir = Paths.get("./output", jobId);
                        int maxWaitSeconds = 30;
                        int polled = 0;
                        while (polled < maxWaitSeconds) {
                            Thread.sleep(2000);
                            polled += 2;
                            if (java.nio.file.Files.exists(jobOutputDir)) {
                                long pngCount = 0;
                                try (var ds = java.nio.file.Files.newDirectoryStream(jobOutputDir, "*.png")) {
                                    for (var ignored : ds) pngCount++;
                                } catch (Exception ignored2) {}
                                if (pngCount > 0) {
                                    System.out.printf("[JOB-MANAGER] Detected %d frame(s) available for [%s] after %ds wait. Stitching...%n",
                                        pngCount, jobId, polled);
                                    break;
                                }
                            }
                        }
                        FrameStitcher stitcher = new FrameStitcher();
                        Path videoPath = stitcher.stitchAvailableFrames(jobId, 30);
                        if (videoPath != null) {
                            job.setVideoUrl("/output/" + jobId + "/" + videoPath.getFileName().toString());
                            System.out.println("[JOB-MANAGER] Partial video stored: " + job.getVideoUrl());
                        } else {
                            System.out.println("[JOB-MANAGER] No frames found to stitch for: " + jobId);
                        }
                    } catch (Exception e) {
                        System.err.println("[JOB-MANAGER] Stitch failed: " + e.getMessage());
                    }
                }, "FrameStitcher-Cancel-" + jobId).start();
            }
        }
    }

    /**
     * Cancels a job without sending network packets (local cancellation).
     *
     * @param jobId Identifier of the job to cancel.
     */
    public void cancelJob(String jobId) {
        cancelJob(jobId, null);
    }

    /**
     * Retrieves a Job by its ID.
     */
    public Job getJob(String jobId) {
        return jobRegistry.get(jobId);
    }

    /**
     * Returns a snapshot map of all tracked jobs.
     */
    public Map<String, Job> getAllJobs() {
        return Collections.unmodifiableMap(jobRegistry);
    }

    public synchronized Job getCurrentActiveJob() {
        return currentActiveJob;
    }

    /**
     * Returns cluster job statistics.
     */
    public String getJobSummary() {
        int queued = 0, running = 0, completed = 0, cancelled = 0, failed = 0;
        for (Job j : jobRegistry.values()) {
            switch (j.getStatus()) {
                case QUEUED -> queued++;
                case RUNNING -> running++;
                case COMPLETED -> completed++;
                case CANCELLED -> cancelled++;
                case FAILED -> failed++;
            }
        }
        return String.format("JobSummary[Total=%d, Queued=%d, Running=%d, Completed=%d, Cancelled=%d, Failed=%d]",
            jobRegistry.size(), queued, running, completed, cancelled, failed);
    }
}
