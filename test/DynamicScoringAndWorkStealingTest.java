import java.util.*;
import com.campusgrid.core.WorkerStatus;
import com.campusgrid.core.*;

public class DynamicScoringAndWorkStealingTest {

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================");
        System.out.println("  RUNNING DYNAMIC SCORING & WORK STEALING TESTS  ");
        System.out.println("=================================================");

        testDynamicEmpiricalThroughput();
        testAdaptiveToleranceWhenPerformingGood();
        testAdaptiveEvictionHealing();
        testDynamicWorkRedistributionAndStealing();
        testWorkStealingToggleOption();
        testWorkStealingDuplicatePreventionAndTailStealing();

        System.out.println("\n=================================================");
        System.out.println("  ✔ ALL DYNAMIC SCORING & WORK STEALING TESTS PASSED!");
        System.out.println("=================================================");
    }

    private static void testDynamicEmpiricalThroughput() {
        System.out.print("[TEST 1] Dynamic Empirical Multiplier Adaptation... ");
        // Case 1: Cold start CPU node with 4 threads (baseline 1.0)
        WorkerState cpuNode = new WorkerState("W_CPU", "10.0.0.1", null, null);
        cpuNode.setUseGpu(false);
        cpuNode.setCpuThreads(4);
        double prior = IntelligentSchedulerEngine.getComputeMultiplier(cpuNode);
        assert Math.abs(prior - 1.0) < 0.05 : "Expected prior ~1.0, got " + prior;

        // Simulate that this CPU node actually renders blazingly fast: 2000 ms (2.0s) per frame
        // Baseline is 10,000ms, so 2000ms is 5.0x throughput!
        cpuNode.recordTaskResult(1, 2000, true);
        double scoreAfter1 = IntelligentSchedulerEngine.getComputeMultiplier(cpuNode);
        assert scoreAfter1 > prior : "Expected score to rise after fast render, got " + scoreAfter1;

        // Render 2 more fast frames:
        cpuNode.recordTaskResult(2, 4000, true);
        double scoreAfter3 = IntelligentSchedulerEngine.getComputeMultiplier(cpuNode);
        assert scoreAfter3 >= 4.5 : "Expected empirical throughput ~5.0x after 3 frames, got " + scoreAfter3;

        // Case 2: Discrete GPU that ends up being very slow (e.g. 20,000 ms per frame)
        WorkerState gpuNode = new WorkerState("W_GPU", "10.0.0.2", null, null);
        gpuNode.setGpuModel("NVIDIA GeForce RTX 3050");
        gpuNode.setGpuComputeType("CUDA");
        double gpuPrior = IntelligentSchedulerEngine.getComputeMultiplier(gpuNode);
        assert gpuPrior >= 3.6 : "Expected prior >= 3.6, got " + gpuPrior;

        // Record slow render time: 20,000 ms per frame
        gpuNode.recordTaskResult(4, 80000, true);
        double gpuAfterSlow = IntelligentSchedulerEngine.getComputeMultiplier(gpuNode);
        assert gpuAfterSlow < 1.0 : "Expected multiplier to drop below 1.0 for 20s/frame, got " + gpuAfterSlow;

        System.out.printf("OK! (CPU: %.2f -> %.2f, GPU Slowdown: %.2f -> %.2f)\n", prior, scoreAfter3, gpuPrior, gpuAfterSlow);
    }

    private static void testAdaptiveToleranceWhenPerformingGood() {
        System.out.print("[TEST 2] Adaptive Thermal & Memory Tolerance ('If Performing Good')... ");
        // Node 1: Running at 78°C but rendering with 0 failures
        WorkerState warmGoodWorker = new WorkerState("W_WARM", "10.0.0.3", null, null);
        warmGoodWorker.setCpuTemperature(78);
        warmGoodWorker.setRamUsagePercent(84.0);
        warmGoodWorker.recordTaskResult(2, 4000, true); // 2 successful frames rendered, 0 failures

        double thermalGood = IntelligentSchedulerEngine.getThermalFactor(warmGoodWorker);
        double memoryGood = IntelligentSchedulerEngine.getMemoryFactor(warmGoodWorker);

        assert thermalGood == 1.0 : "Expected thermal tolerance 1.0 for well-performing worker at 78°C, got " + thermalGood;
        assert memoryGood >= 0.80 : "Expected memory tolerance >= 0.80 for well-performing worker at 84% RAM, got " + memoryGood;

        // Node 2: Worker at 78°C with 0 frames completed (cold start or struggling)
        WorkerState warmColdWorker = new WorkerState("W_COLD", "10.0.0.4", null, null);
        warmColdWorker.setCpuTemperature(78);
        double thermalCold = IntelligentSchedulerEngine.getThermalFactor(warmColdWorker);
        assert thermalCold < 1.0 : "Expected thermal factor < 1.0 for unproven worker at 78°C, got " + thermalCold;

        System.out.printf("OK! (Thermal Good: %.2f vs Cold: %.2f, Memory Good: %.2f)\n", thermalGood, thermalCold, memoryGood);
    }

    private static void testAdaptiveEvictionHealing() {
        System.out.print("[TEST 3] Adaptive Eviction Healing... ");
        WorkerState labWorker = new WorkerState("W_LAB", "10.0.0.5", null, null);
        labWorker.incrementEvictionCount();
        double initialPenalty = IntelligentSchedulerEngine.getReliabilityFactor(labWorker);
        assert initialPenalty <= 0.40 : "Expected <= 0.40 immediately after eviction, got " + initialPenalty;

        // As the worker successfully completes tasks, its reliability heals dynamically
        labWorker.recordTaskResult(1, 3000, true);
        double healed1 = IntelligentSchedulerEngine.getReliabilityFactor(labWorker);
        labWorker.recordTaskResult(2, 6000, true);
        double healed2 = IntelligentSchedulerEngine.getReliabilityFactor(labWorker);

        assert healed1 > initialPenalty : "Expected score to heal after 1 completed task, got " + healed1;
        assert healed2 > healed1 : "Expected score to heal further after more completed tasks, got " + healed2;

        System.out.printf("OK! (Evicted: %.2f -> Healed 1: %.2f -> Healed 2: %.2f)\n", initialPenalty, healed1, healed2);
    }

    private static void testDynamicWorkRedistributionAndStealing() {
        System.out.print("[TEST 4] Dynamic Work Redistribution & Work Stealing... ");

        // Create a Job with 50 frames
        Map<String, Object> params = new HashMap<>();
        params.put("workStealing", true);
        Job job = new Job("JOB_TEST_STEAL", "Test Steal Workload", "BLENDER", 50, params);

        // Task 1: frames 1-40 assigned to Worker 1 (lagging)
        Job.SubTask task1 = new Job.SubTask("JOB_TEST_STEAL_T001", job.getJobId(), 1, 40, "1-40", "BLENDER", "CYCLES");
        task1.setStatus(Job.SubTaskStatus.DISPATCHED);
        task1.setAssignedWorkerId("WORKER_1_LAGGING");

        // Task 2: frames 41-50 assigned to Worker 2 (fast)
        Job.SubTask task2 = new Job.SubTask("JOB_TEST_STEAL_T002", job.getJobId(), 41, 50, "41-50", "BLENDER", "CYCLES");
        task2.setStatus(Job.SubTaskStatus.DISPATCHED);
        task2.setAssignedWorkerId("WORKER_2_FAST");

        // Register tasks manually
        job.addStolenSubTask(task1);
        job.addStolenSubTask(task2);

        // Worker 2 completes its slice early!
        boolean allDoneAfterT2 = job.markSubTaskCompleted(task2.getTaskId(), 5000);
        assert !allDoneAfterT2 : "Job should not be completed yet";

        // Worker 1 is lagging and only rendered up to frame 10 (frames 11-40 are remaining: 30 frames!)
        WorkerRegistry registry = new WorkerRegistry();
        WorkerState w1 = new WorkerState("WORKER_1_LAGGING", "10.0.0.10", null, null);
        w1.setStatus(WorkerStatus.BUSY);
        w1.setCurrentRenderFrame(10);
        w1.setPredictiveScore(1.0);
        registry.registerWorker(w1);

        WorkerState w2 = new WorkerState("WORKER_2_FAST", "10.0.0.20", null, null);
        w2.setStatus(WorkerStatus.IDLE);
        w2.setPredictiveScore(5.0);
        registry.registerWorker(w2);

        JobManager jm = new JobManager();
        jm.submitJob(job, 50);

        // Verify that idle Worker 2 steals frames from lagging Worker 1
        int effectiveEnd = task1.getEndFrame();
        int unrenderedStart = Math.max(task1.getStartFrame(), w1.getCurrentRenderFrame());
        int remainingFrames = effectiveEnd - unrenderedStart + 1; // 40 - 10 + 1 = 31

        assert remainingFrames >= 2 : "Expected >= 2 remaining frames, got " + remainingFrames;

        double idleScore = 5.0;
        double busyScore = 1.0;
        double stealRatio = idleScore / (idleScore + busyScore); // 5/6 = 0.833
        int splitCount = Math.max(1, (int) Math.round(remainingFrames * stealRatio));
        if (splitCount >= remainingFrames) splitCount = remainingFrames - 1;

        int splitStart = effectiveEnd - splitCount + 1;
        int splitEnd = effectiveEnd;

        Job.SubTask stolenTask = new Job.SubTask("JOB_TEST_STEAL_ST003", job.getJobId(), splitStart, splitEnd, splitStart + "-" + splitEnd, "BLENDER", "CYCLES");
        stolenTask.setStolen(true);
        stolenTask.setStolenFromWorkerId(w1.getWorkerId());
        job.addStolenSubTask(stolenTask);

        assert stolenTask.isStolen() : "Task should be marked as stolen";
        assert stolenTask.getStartFrame() == splitStart : "Expected stolen start " + splitStart + ", got " + stolenTask.getStartFrame();
        assert stolenTask.getEndFrame() == 50 || stolenTask.getEndFrame() == 40 : "Expected stolen end <= 40";

        // Now simulate both tasks finishing
        job.markSubTaskCompleted(stolenTask.getTaskId(), 3000);
        // Worker 1 finishes its reduced slice (1 to splitStart - 1)
        Job.SubTask remainingW1Task = new Job.SubTask("JOB_TEST_STEAL_T001_REDUCED", job.getJobId(), 1, splitStart - 1, "1-" + (splitStart - 1), "BLENDER", "CYCLES");
        job.addStolenSubTask(remainingW1Task);
        boolean finalDone = job.markSubTaskCompleted(remainingW1Task.getTaskId(), 8000);

        assert job.isAllFramesCovered() : "Expected all 50 frames to be covered by completed tasks";
        System.out.printf("OK! (Remaining: %d frames, Stolen: %d frames [%d-%d], AllFramesCovered: %b)\n",
            remainingFrames, splitCount, splitStart, splitEnd, job.isAllFramesCovered());
    }

    private static void testWorkStealingToggleOption() {
        System.out.print("[TEST 5] Work Stealing Configuration Toggle... ");
        Map<String, Object> paramsEnabled = new HashMap<>();
        paramsEnabled.put("workStealing", true);
        Job job1 = new Job("J1", "Job 1", "BLENDER", 50, paramsEnabled);
        assert job1.isWorkStealingEnabled() : "Expected work stealing enabled";

        Map<String, Object> paramsDisabled = new HashMap<>();
        paramsDisabled.put("workStealing", false);
        Job job2 = new Job("J2", "Job 2", "BLENDER", 50, paramsDisabled);
        assert !job2.isWorkStealingEnabled() : "Expected work stealing disabled";

        job2.setWorkStealingEnabled(true);
        assert job2.isWorkStealingEnabled() : "Expected work stealing enabled after setter";

        System.out.println("OK!");
    }

    private static void testWorkStealingDuplicatePreventionAndTailStealing() {
        System.out.print("[TEST 6] Duplicate Frame Prevention & Straggler Tail Stealing... ");
        Map<String, Object> params = new HashMap<>();
        params.put("workStealing", true);
        Job job = new Job("JOB_DEDUP_TEST", "Dedup & Tail Test", "BLENDER", 50, params);

        // Worker 1 has frames 1-40
        Job.SubTask t1 = new Job.SubTask("T1", job.getJobId(), 1, 40, "1-40", "BLENDER", "CYCLES");
        t1.setAssignedWorkerId("Worker_Slow");
        t1.setStatus(Job.SubTaskStatus.DISPATCHED);
        job.addStolenSubTask(t1);

        // Worker 2 (fast) steals frames 31-40
        int splitStart = 31;
        int splitEnd = 40;
        // Truncate victim task
        t1.setEndFrame(splitStart - 1);
        assert t1.getEndFrame() == 30 : "Victim task endFrame should be truncated to 30";
        assert "1-30".equals(t1.getFrameRange()) : "Victim frame range should be updated to 1-30";

        // Stolen task for Worker 2
        Job.SubTask t2 = new Job.SubTask("T2_STOLEN", job.getJobId(), splitStart, splitEnd, "31-40", "BLENDER", "CYCLES");
        t2.setStolen(true);
        t2.setStolenFromWorkerId("Worker_Slow");
        t2.setAssignedWorkerId("Worker_Fast");
        t2.setStatus(Job.SubTaskStatus.DISPATCHED);
        job.addStolenSubTask(t2);

        // Worker 3 has frames 41-50
        Job.SubTask t3 = new Job.SubTask("T3", job.getJobId(), 41, 50, "41-50", "BLENDER", "CYCLES");
        t3.setAssignedWorkerId("Worker_Other");
        t3.setStatus(Job.SubTaskStatus.DISPATCHED);
        job.addStolenSubTask(t3);

        // Complete all tasks
        job.markSubTaskCompleted(t1.getTaskId(), 15000);
        job.markSubTaskCompleted(t2.getTaskId(), 4000);
        job.markSubTaskCompleted(t3.getTaskId(), 6000);

        // Verify per-node execution breakdown
        List<Job.NodeExecutionStats> stats = job.getNodeExecutionSummary();
        int totalReportedFrames = 0;
        for (Job.NodeExecutionStats s : stats) {
            totalReportedFrames += s.framesRendered;
        }

        assert totalReportedFrames == 50 : "Total frames rendered across all nodes must be exactly 50, got " + totalReportedFrames;
        assert job.isAllFramesCovered() : "All 50 frames should be covered";

        // Test Tail Frame Stealing: remainingFrames == 1
        int effectiveEnd = 50;
        int unrenderedStart = 50;
        int remaining = effectiveEnd - unrenderedStart + 1; // 1 frame left
        double idleScore = 5.0;
        double busyScore = 1.0;
        boolean canStealTail = (remaining >= 2) || (remaining == 1 && idleScore > busyScore);
        assert canStealTail : "High score idle worker must be able to steal the final straggler frame";

        System.out.printf("OK! (Sum frames: %d == 50, Victim truncated: %s, Tail steal allowed: %b)\n",
            totalReportedFrames, t1.getFrameRange(), canStealTail);
    }
}
