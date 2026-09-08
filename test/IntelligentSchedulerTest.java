import java.util.*;
import com.campusgrid.core.WorkerStatus;

public class IntelligentSchedulerTest {

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================");
        System.out.println("  RUNNING INTELLIGENT SCHEDULER & METRICS TESTS  ");
        System.out.println("=================================================");

        testThermalCurve();
        testMemoryThreshold();
        testComputeMultipliers();
        testEvictionPenaltyAndRisk();
        testPredictiveFrameSlicing();
        testJobExecutionDurationAndBreakdown();

        System.out.println("\n=================================================");
        System.out.println("  ✔ ALL TESTS PASSED SUCCESSFULLY!               ");
        System.out.println("=================================================");
    }

    private static void testThermalCurve() {
        System.out.print("[TEST 1] Thermal Penalty Curve... ");
        double t60 = IntelligentSchedulerEngine.getThermalFactor(60);
        double t75 = IntelligentSchedulerEngine.getThermalFactor(75);
        double t85 = IntelligentSchedulerEngine.getThermalFactor(85);
        double t90 = IntelligentSchedulerEngine.getThermalFactor(90);

        assert t60 == 1.0 : "Expected 1.0 at 60°C, got " + t60;
        assert t75 < 1.0 && t75 > 0.85 : "Expected ~0.90 at 75°C, got " + t75;
        assert t85 < 0.60 && t85 > 0.45 : "Expected ~0.53 at 85°C, got " + t85;
        assert t90 <= 0.05 : "Expected critical throttle <= 0.05 at 90°C, got " + t90;

        System.out.printf("OK! (60°C: %.2f, 75°C: %.2f, 85°C: %.2f, 90°C: %.2f)\n", t60, t75, t85, t90);
    }

    private static void testMemoryThreshold() {
        System.out.print("[TEST 2] RAM Pressure Threshold... ");
        WorkerState normalWorker = new WorkerState("W1", "10.0.0.1", null, null);
        normalWorker.setRamUsagePercent(45.0);
        normalWorker.setFreeRamMB(4096);
        double normalMem = IntelligentSchedulerEngine.getMemoryFactor(normalWorker);

        WorkerState highMemWorker = new WorkerState("W2", "10.0.0.2", null, null);
        highMemWorker.setRamUsagePercent(92.0);
        highMemWorker.setFreeRamMB(512);
        double highMem = IntelligentSchedulerEngine.getMemoryFactor(highMemWorker);

        assert normalMem > 0.90 : "Expected > 0.90 for normal memory, got " + normalMem;
        assert highMem <= 0.20 : "Expected <= 0.20 for high memory pressure, got " + highMem;

        System.out.printf("OK! (Normal: %.2f, High Pressure: %.2f)\n", normalMem, highMem);
    }

    private static void testComputeMultipliers() {
        System.out.print("[TEST 3] Compute Multipliers... ");
        WorkerState rtxWorker = new WorkerState("W_RTX", "10.0.0.3", null, null);
        rtxWorker.setGpuModel("NVIDIA GeForce RTX 4080");
        rtxWorker.setGpuComputeType("OPTIX");
        double rtxScore = IntelligentSchedulerEngine.getComputeMultiplier(rtxWorker);

        WorkerState macWorker = new WorkerState("W_MAC", "10.0.0.4", null, null);
        macWorker.setGpuModel("Apple M1 (7 Cores)");
        macWorker.setGpuComputeType("METAL");
        double macScore = IntelligentSchedulerEngine.getComputeMultiplier(macWorker);

        WorkerState cpuWorker = new WorkerState("W_CPU", "10.0.0.5", null, null);
        cpuWorker.setUseGpu(false);
        cpuWorker.setCpuThreads(8);
        double cpuScore = IntelligentSchedulerEngine.getComputeMultiplier(cpuWorker);

        assert rtxScore >= 4.5 : "Expected >= 4.5 for RTX, got " + rtxScore;
        assert macScore >= 3.0 : "Expected >= 3.0 for Apple Metal, got " + macScore;
        assert cpuScore >= 1.0 && cpuScore < 2.0 : "Expected 1.0-2.0 for 8-thread CPU, got " + cpuScore;

        System.out.printf("OK! (RTX: %.1f, Metal: %.1f, CPU-8T: %.2f)\n", rtxScore, macScore, cpuScore);
    }

    private static void testEvictionPenaltyAndRisk() {
        System.out.print("[TEST 4] Student Eviction Penalty & Risk... ");
        WorkerState worker = new WorkerState("W_LAB", "10.0.0.6", null, null);
        double initialRel = IntelligentSchedulerEngine.getReliabilityFactor(worker);

        worker.incrementEvictionCount();
        double evictedRel = IntelligentSchedulerEngine.getReliabilityFactor(worker);

        assert initialRel == 1.0 : "Expected 1.0 for fresh worker, got " + initialRel;
        assert evictedRel < 0.50 : "Expected < 0.50 for recently evicted worker, got " + evictedRel;

        System.out.printf("OK! (Fresh: %.2f, Evicted: %.2f)\n", initialRel, evictedRel);
    }

    private static void testPredictiveFrameSlicing() {
        System.out.print("[TEST 5] Predictive Synchronized Frame Slicing... ");
        WorkerState fastWorker = new WorkerState("FAST", "10.0.0.10", null, null);
        fastWorker.setGpuModel("NVIDIA GeForce RTX 4090");
        fastWorker.setGpuComputeType("OPTIX");
        fastWorker.setCpuTemperature(55);
        fastWorker.setRamUsagePercent(30.0);

        WorkerState slowWorker = new WorkerState("SLOW", "10.0.0.11", null, null);
        slowWorker.setUseGpu(false);
        slowWorker.setCpuThreads(4);
        slowWorker.setCpuTemperature(65);
        slowWorker.setRamUsagePercent(50.0);

        List<WorkerState> workers = List.of(fastWorker, slowWorker);
        int totalFrames = 60;
        List<Integer> slices = IntelligentSchedulerEngine.partitionJobFrames(totalFrames, workers);

        int sum = 0;
        for (int s : slices) sum += s;

        assert sum == totalFrames : "Expected sum=" + totalFrames + ", got " + sum;
        assert slices.size() == 2 : "Expected 2 slices, got " + slices.size();
        assert slices.get(0) > slices.get(1) : "Expected fast worker to get more frames (" + slices.get(0) + " vs " + slices.get(1) + ")";

        System.out.printf("OK! (Allocated: %d frames to FAST, %d frames to SLOW, Total: %d)\n",
            slices.get(0), slices.get(1), sum);
    }

    private static void testJobExecutionDurationAndBreakdown() {
        System.out.print("[TEST 6] Job Duration & Per-Node Breakdown... ");
        Job job = new Job("JOB_TEST_01", "Bench Animation", "BLENDER", 50, null);
        List<Job.SubTask> tasks = job.sliceIntoFrameRanges(25);
        assert tasks.size() == 2 : "Expected 2 tasks";

        Job.SubTask t1 = tasks.get(0);
        t1.setAssignedWorkerId("Worker_A");
        t1.setDispatchedTimestamp(System.currentTimeMillis() - 10000);
        job.markSubTaskCompleted(t1.getTaskId(), 9500);

        Job.SubTask t2 = tasks.get(1);
        t2.setAssignedWorkerId("Worker_B");
        t2.setDispatchedTimestamp(System.currentTimeMillis() - 12000);
        job.markSubTaskCompleted(t2.getTaskId(), 11800);

        long wallClock = job.getWallClockDurationMs();
        long computeTime = job.getTotalComputeDurationMs();
        assert wallClock > 0 : "Expected positive wall-clock duration";
        assert computeTime == (9500 + 11800) : "Expected computeTime=" + (9500 + 11800) + ", got " + computeTime;

        List<Job.NodeExecutionStats> nodeStats = job.getNodeExecutionSummary();
        assert nodeStats.size() == 2 : "Expected 2 nodes in summary, got " + nodeStats.size();

        Job.NodeExecutionStats sA = nodeStats.stream().filter(s -> s.workerId.equals("Worker_A")).findFirst().orElseThrow();
        Job.NodeExecutionStats sB = nodeStats.stream().filter(s -> s.workerId.equals("Worker_B")).findFirst().orElseThrow();

        assert sA.framesRendered == 25 : "Expected 25 frames for Worker_A";
        assert sA.durationMs == 9500 : "Expected 9500ms for Worker_A, got " + sA.durationMs;
        assert sA.fps > 2.0 : "Expected fps > 2.0, got " + sA.fps;

        assert sB.framesRendered == 25 : "Expected 25 frames for Worker_B";
        assert sB.durationMs == 11800 : "Expected 11800ms for Worker_B, got " + sB.durationMs;

        System.out.printf("OK! (Wall: %s, Total Compute: %s, %s: %s [%.1f FPS], %s: %s [%.1f FPS])\n",
            job.getFormattedWallClockDuration(), job.getFormattedComputeDuration(),
            sA.workerId, sA.formattedDuration, sA.fps,
            sB.workerId, sB.formattedDuration, sB.fps);
    }
}
