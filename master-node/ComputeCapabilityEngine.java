import java.util.*;
import com.campusgrid.core.WorkerStatus;

/**
 * CAMPUS GRID - COMPUTE CAPABILITY ENGINE
 * 
 * Evaluates worker node specifications (GPU model, compute backend, CPU cores)
 * to compute normalized performance weights and partition animation frames
 * proportionally across heterogeneous cluster nodes.
 */
public class ComputeCapabilityEngine {

    /**
     * Calculates the normalized Compute Capability Score for a worker node.
     * Higher score = faster rendering capacity = more frames allocated.
     *
     * @param worker The worker node to evaluate.
     * @return Multiplier score (e.g., 5.0 for RTX GPU, 1.0 for CPU).
     */
    public static double calculateScore(WorkerState worker) {
        return IntelligentSchedulerEngine.calculateScore(worker);
    }

    /**
     * Computes spec-weighted frame slices across active workers for a given total frame count.
     *
     * @param totalFrames Total frames in the render job.
     * @param workers List of active worker nodes.
     * @return List of frame counts partitioned proportionally by hardware capability.
     */
    public static List<Integer> partitionFrames(int totalFrames, List<WorkerState> workers) {
        return IntelligentSchedulerEngine.partitionJobFrames(totalFrames, workers);
    }
}
