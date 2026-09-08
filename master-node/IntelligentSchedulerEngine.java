import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.util.*;
import com.campusgrid.core.WorkerStatus;

/**
 * CAMPUS GRID - INTELLIGENT PREDICTIVE SCHEDULER ENGINE
 * 
 * Enterprise-grade scheduling and dynamic capability scoring engine:
 * 1. The Compute Multiplier: Differentiates NVIDIA OptiX/RTX/CUDA, Apple Metal (M1-M4),
 *    AMD HIP/Radeon, Intel Arc, Integrated GPUs, and multi-core CPU threads.
 * 2. The Thermal Penalty: Safeguards nodes from hardware throttling or damage with smooth
 *    linear decay above 70°C, steep exponential drop above 80°C, and quarantine above 88°C.
 * 3. The Reliability Weight: Rewards nodes with high task success rates and penalizes nodes
 *    with frequent student evictions.
 * 4. The RAM Threshold: Bypasses or throttles workers with high memory pressure (>88% RAM or <1GB free).
 * 5. Eviction Risk Prediction: Analyzes historical evictions and campus lab hours (09:00-18:00 weekdays)
 *    to constrain chunk sizes on shared lab PCs.
 * 6. Predictive Dynamic Frame Slicing: Partitions total animation frames proportionally so all
 *    heterogeneous nodes finish rendering at approximately the exact same wall-clock second.
 */
public class IntelligentSchedulerEngine {

    // Baseline reference render speed: 10.0 seconds per frame on a 1.0 baseline CPU
    public static final double BASELINE_SEC_PER_FRAME = 10.0;

    /**
     * Calculates the dynamic, multi-factor Capability Score for a worker node.
     *
     * @param worker The worker state to evaluate.
     * @return Positive capability score (e.g. 5.2 for fast node, 0.4 for throttled/evicted node).
     */
    public static double calculateScore(WorkerState worker) {
        if (worker == null || worker.getStatus() == WorkerStatus.OFFLINE || worker.getStatus() == WorkerStatus.EVICTED) {
            return 0.1;
        }

        // 1. Dynamic Compute Multiplier (Empirical measured throughput + hardware cold-start prior)
        double computeMultiplier = getComputeMultiplier(worker);

        // 2. Adaptive Thermal Penalty Factor (Nominal if performing smoothly, throttles if dangerous heat)
        double thermalFactor = getThermalFactor(worker);

        // 3. Adaptive Reliability & Eviction Weight (Heals previous eviction penalties with proven completed work)
        double reliabilityFactor = getReliabilityFactor(worker);

        // 4. Adaptive Memory Pressure Factor (Tolerates moderate memory if rendering without OOM)
        double memoryFactor = getMemoryFactor(worker);

        double totalScore = computeMultiplier * thermalFactor * reliabilityFactor * memoryFactor;

        // Ensure a healthy minimum score floor for connected online nodes
        totalScore = Math.max(0.1, Math.round(totalScore * 100.0) / 100.0);

        // Update worker's cached predictive score
        worker.setPredictiveScore(totalScore);

        return totalScore;
    }

    /**
     * Calculates the dynamic compute multiplier.
     * Starts with a hardware baseline prior for cold-start workers,
     * but dynamically adapts based on authentic runtime measured throughput (average ms per frame / FPS).
     * 
     * If a machine (even a CPU or integrated GPU) is delivering fast render times, its multiplier rises dynamically!
     * If a high-end discrete GPU is lagging or throttling, its multiplier drops to match its actual throughput.
     */
    public static double getComputeMultiplier(WorkerState worker) {
        double hardwarePrior = getHardwareBaselineMultiplier(worker);

        // Check if we have authentic empirical performance data
        double avgMsPerFrame = worker.getAverageMsPerFrame();
        int historicalFrames = worker.getHistoricalFramesRendered();

        if (avgMsPerFrame > 0.0 && historicalFrames > 0) {
            // Baseline CPU reference: 10,000 ms (10.0s) per frame is defined as 1.0x
            // e.g., 2,000 ms per frame -> 10000 / 2000 = 5.0x
            // e.g., 1,000 ms per frame -> 10000 / 1000 = 10.0x
            // e.g., 20,000 ms per frame -> 10000 / 20000 = 0.5x
            double empiricalMultiplier = BASELINE_SEC_PER_FRAME / Math.max(0.2, (avgMsPerFrame / 1000.0));

            // Smooth Bayesian transition: progressively trust empirical data as more frames are completed
            // At 1 frame: 33% empirical, 67% prior
            // At 2 frames: 67% empirical, 33% prior
            // At >=3 frames: 100% empirical throughput!
            double confidence = Math.min(1.0, historicalFrames / 3.0);
            return (1.0 - confidence) * hardwarePrior + (confidence * empiricalMultiplier);
        }

        return hardwarePrior;
    }

    /**
     * Cold-start baseline multiplier derived strictly from hardware device names and architecture.
     */
    public static double getHardwareBaselineMultiplier(WorkerState worker) {
        if (!worker.isUseGpu()) {
            return getCpuOnlyMultiplier(worker);
        }

        String gpu = (worker.getGpuModel() != null) ? worker.getGpuModel().toUpperCase() : "CPU";
        String computeType = (worker.getGpuComputeType() != null) ? worker.getGpuComputeType().toUpperCase() : "NONE";

        // 1. Tier 1: High-End Discrete GPUs (NVIDIA RTX 40/30/20, OptiX, Titan, A100, Quadro)
        if (gpu.contains("RTX 40") || gpu.contains("RTX 30") || gpu.contains("RTX 20") ||
            gpu.contains("TITAN") || gpu.contains("A100") || gpu.contains("A4000") ||
            gpu.contains("QUADRO") || computeType.equals("OPTIX")) {
            return 5.0;
        }

        // 2. Tier 2: Mid/High-Performance Discrete GPUs (NVIDIA GTX, CUDA, Apple Silicon Metal, AMD HIP/Radeon RX, Intel Arc)
        if (computeType.equals("METAL") || gpu.contains("APPLE") || gpu.contains("M1") ||
            gpu.contains("M2") || gpu.contains("M3") || gpu.contains("M4")) {
            // Apple Silicon Metal: Check for Pro/Max/Ultra tiers
            if (gpu.contains("ULTRA")) return 5.2;
            if (gpu.contains("MAX")) return 4.5;
            if (gpu.contains("PRO")) return 3.8;
            return 3.4; // Base M1/M2/M3/M4
        }

        if (computeType.equals("CUDA") || gpu.contains("GTX") || gpu.contains("NVIDIA")) {
            return 3.6;
        }

        if (computeType.equals("HIP") || gpu.contains("RADEON RX") || gpu.contains("ARC")) {
            return 3.2;
        }

        // 3. Tier 3: Integrated / Mobile GPUs (Intel Iris Xe, UHD, AMD Radeon 740M/760M/780M, Vega, ONEAPI)
        if (gpu.contains("RADEON") || gpu.contains("IRIS") || gpu.contains("UHD") ||
            computeType.equals("ONEAPI") || gpu.contains("VEGA")) {
            return 2.0;
        }

        // 4. Fallback: CPU-only capability
        return getCpuOnlyMultiplier(worker);
    }

    private static double getCpuOnlyMultiplier(WorkerState worker) {
        int threads = worker.getCpuThreads() > 0 ? worker.getCpuThreads() : worker.getCpuCores();
        if (threads <= 0) threads = 4;
        // Baseline 4-thread CPU = 1.0; scales +0.08 per extra thread up to 2.5
        return Math.min(2.5, Math.max(0.8, 1.0 + (threads - 4) * 0.08));
    }

    /**
     * Adaptive thermal factor taking into account whether the machine is performing well.
     * "If it is performing good then its okay":
     * If the machine is rendering frames smoothly without failures, normal operational heat
     * (up to 80°C) is treated as nominal (1.0). Throttling applies above 80°C, and emergency quarantine
     * at >= 88°C protects hardware from damage.
     */
    public static double getThermalFactor(WorkerState worker) {
        if (worker == null) return 1.0;
        int tempCelsius = worker.getCpuTemperature();
        if (tempCelsius <= 0) return 1.0; // Sensor unavailable

        boolean isPerformingGood = worker.getHistoricalFramesRendered() > 0 && worker.getFailedTasksCount() == 0;

        if (tempCelsius <= 72 || (isPerformingGood && tempCelsius <= 80)) {
            return 1.0; // Nominal
        }

        if (tempCelsius <= 80) {
            return 1.0 - (0.015 * (tempCelsius - 72));
        }

        if (tempCelsius < 88) {
            double steepness = isPerformingGood ? 0.05 : 0.08;
            return 0.85 * Math.exp(-steepness * (tempCelsius - 80));
        }

        // >= 88°C Critical thermal threshold
        return 0.05;
    }

    public static double getThermalFactor(int tempCelsius) {
        if (tempCelsius <= 0) return 1.0;
        if (tempCelsius <= 70) return 1.0;
        if (tempCelsius <= 80) return 1.0 - (0.02 * (tempCelsius - 70));
        if (tempCelsius < 88) return 0.80 * Math.exp(-0.08 * (tempCelsius - 80));
        return 0.05;
    }

    /**
     * Adaptive reliability and eviction weight.
     * Evaluates task success rate and heals past eviction penalties rapidly as the node
     * demonstrates stability by rendering tasks.
     */
    public static double getReliabilityFactor(WorkerState worker) {
        if (worker == null) return 1.0;
        int completed = worker.getCompletedTasksCount();
        int failed = worker.getFailedTasksCount();
        double successRate = (double) (completed + 1) / (completed + failed + 1);

        int evictions = worker.getEvictionCount();
        if (evictions == 0) {
            return Math.max(0.20, successRate);
        }

        // If the worker has successfully rendered tasks since an eviction, reward proven recovery!
        int recoveryBonus = Math.min(4, completed);
        double evictionBase = 0.50 + (0.12 * recoveryBonus); // 0.50 -> 0.62 -> 0.74 -> 0.86 -> 0.98

        long msSinceEviction = System.currentTimeMillis() - worker.getLastEvictionTimestamp();
        if (msSinceEviction < 300_000 && completed == 0) { // Recent eviction with 0 completed tasks
            evictionBase = 0.35;
        }

        return Math.max(0.20, Math.min(1.0, successRate * evictionBase));
    }

    /**
     * Adaptive memory pressure factor.
     * Blender headless renders typically need 300MB - 800MB. If a worker has sufficient headroom
     * and is actively rendering without OOM errors, avoid harsh slashing.
     */
    public static double getMemoryFactor(WorkerState worker) {
        if (worker == null) return 1.0;
        double ramUsage = worker.getRamUsagePercent();
        long freeMb = worker.getFreeRamMB();

        boolean isPerformingGood = worker.getHistoricalFramesRendered() > 0 && worker.getFailedTasksCount() == 0;

        // Danger zone: under 350 MB free RAM risks kernel OOM killer or thrashing
        if (freeMb > 0 && freeMb < 350) {
            return 0.20;
        }

        if (ramUsage >= 88.0 || (freeMb > 0 && freeMb < 1024)) {
            return isPerformingGood ? 0.80 : 0.20;
        }

        if (ramUsage > 75.0) {
            return isPerformingGood ? 0.85 : 0.70;
        }

        return 1.0 - ((ramUsage / 100.0) * 0.10);
    }

    /**
     * Predicts whether a worker is at high risk of student eviction based on
     * historical evictions and campus lab schedule hours (09:00 - 18:00 Mon-Fri).
     */
    public static boolean isHighEvictionRisk(WorkerState worker) {
        if (worker.getEvictionCount() == 0) return false;

        LocalDateTime now = LocalDateTime.now();
        DayOfWeek day = now.getDayOfWeek();
        int hour = now.getHour();

        boolean isWeekday = (day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY);
        boolean isLabHours = (hour >= 9 && hour <= 18);

        return isWeekday && isLabHours;
    }

    /**
     * Gets maximum frame chunk size allowed for a worker based on eviction risk.
     * High-risk lab PCs get smaller chunks (5-10 frames) so student interruption loses minimal work.
     */
    public static int getMaxSliceSizeForWorker(WorkerState worker, int totalFrames) {
        if (isHighEvictionRisk(worker)) {
            return Math.min(10, Math.max(2, totalFrames / 4));
        }
        return totalFrames; // No artificial cap for stable/dedicated nodes
    }

    /**
     * Predicts the estimated execution time in seconds for a worker rendering N frames.
     */
    public static double predictExecutionSeconds(WorkerState worker, int frames) {
        if (frames <= 0) return 0.0;
        double avgMsPerFrame = worker.getAverageMsPerFrame();
        if (avgMsPerFrame > 0.0) {
            return (avgMsPerFrame / 1000.0) * frames;
        }

        double score = calculateScore(worker);
        double secPerFrame = BASELINE_SEC_PER_FRAME / Math.max(0.5, score);
        return secPerFrame * frames;
    }

    /**
     * Partitions total frames proportionally across active workers so that
     * all nodes complete their tasks at approximately the exact same wall-clock second.
     *
     * @param totalFrames Total frames in the animation job.
     * @param workers List of active worker nodes.
     * @return List of frame counts partitioned by predictive capability.
     */
    public static List<Integer> partitionJobFrames(int totalFrames, List<WorkerState> workers) {
        List<Integer> slices = new ArrayList<>();
        if (workers == null || workers.isEmpty() || totalFrames <= 0) {
            slices.add(Math.max(1, totalFrames));
            return slices;
        }

        if (workers.size() == 1 || totalFrames == 1) {
            slices.add(totalFrames);
            return slices;
        }

        // Calculate scores for all workers
        double[] scores = new double[workers.size()];
        double totalScore = 0.0;
        for (int i = 0; i < workers.size(); i++) {
            scores[i] = calculateScore(workers.get(i));
            totalScore += scores[i];
        }

        if (totalScore <= 0.0) {
            totalScore = workers.size();
            Arrays.fill(scores, 1.0);
        }

        int allocated = 0;
        for (int i = 0; i < workers.size(); i++) {
            WorkerState w = workers.get(i);
            int proportional = (int) Math.round((double) totalFrames * (scores[i] / totalScore));
            proportional = Math.max(1, proportional);

            // Cap high eviction risk nodes
            int maxCap = getMaxSliceSizeForWorker(w, totalFrames);
            proportional = Math.min(proportional, maxCap);

            slices.add(proportional);
            allocated += proportional;
        }

        // Distribute remainder so sum of slices equals totalFrames exactly
        int difference = totalFrames - allocated;
        if (difference != 0) {
            // Find highest capability worker that is NOT at max cap to absorb remainder
            int bestIdx = 0;
            double bestScore = -1.0;
            for (int i = 0; i < scores.length; i++) {
                if (scores[i] > bestScore && !isHighEvictionRisk(workers.get(i))) {
                    bestScore = scores[i];
                    bestIdx = i;
                }
            }
            int updated = slices.get(bestIdx) + difference;
            if (updated >= 1) {
                slices.set(bestIdx, updated);
            } else {
                slices.set(0, Math.max(1, slices.get(0) + difference));
            }
        }

        return slices;
    }
}
