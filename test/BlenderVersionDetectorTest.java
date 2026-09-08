import java.io.File;
import java.nio.charset.StandardCharsets;
import com.campusgrid.core.BlenderVersionDetector;
import com.campusgrid.core.BlenderJobMetadata;
import com.campusgrid.core.TaskAssignmentPayload;

public class BlenderVersionDetectorTest {

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================");
        System.out.println("  RUNNING BLENDER FAST BINARY HEADER TESTS       ");
        System.out.println("=================================================");

        testSyntheticStandardHeaders();
        testSyntheticExtendedHeaders();
        testRealBlendFiles();
        testCompatibilityRules();
        testJobMetadataDTOIntegration();

        System.out.println("\n=================================================");
        System.out.println("  ✔ ALL BLENDER VERSION TESTS PASSED!            ");
        System.out.println("=================================================");
    }

    private static void testSyntheticStandardHeaders() {
        System.out.print("[TEST 1] Synthetic Standard 12-byte Headers... ");

        byte[] v340 = "BLENDER-v340".getBytes(StandardCharsets.US_ASCII);
        byte[] v420 = "BLENDER-v420".getBytes(StandardCharsets.US_ASCII);
        byte[] v404 = "BLENDER-v404".getBytes(StandardCharsets.US_ASCII);
        byte[] v521 = "BLENDER-v521".getBytes(StandardCharsets.US_ASCII);
        byte[] v280 = "BLENDER_v280".getBytes(StandardCharsets.US_ASCII);

        assert "3.4.0".equals(BlenderVersionDetector.detectVersion(v340)) : "Failed v340";
        assert "4.2.0".equals(BlenderVersionDetector.detectVersion(v420)) : "Failed v420";
        assert "4.0.4".equals(BlenderVersionDetector.detectVersion(v404)) : "Failed v404";
        assert "5.2.1".equals(BlenderVersionDetector.detectVersion(v521)) : "Failed v521";
        assert "2.8.0".equals(BlenderVersionDetector.detectVersion(v280)) : "Failed v280";

        System.out.println("OK! (3.4.0, 4.2.0, 4.0.4, 5.2.1, 2.8.0)");
    }

    private static void testSyntheticExtendedHeaders() {
        System.out.print("[TEST 2] Synthetic Extended Headers... ");

        byte[] v0501 = "BLENDER17-01v0501REND".getBytes(StandardCharsets.US_ASCII);
        String detected = BlenderVersionDetector.detectVersion(v0501);
        assert "5.1.0".equals(detected) : "Expected 5.1.0, got " + detected;

        System.out.println("OK! (" + detected + ")");
    }

    private static void testRealBlendFiles() {
        System.out.print("[TEST 3] Probing Real Files on Disk... ");

        File f1 = new File("uploads/JOB_1788372647038_test__1_.blend");
        if (f1.exists()) {
            String v1 = BlenderVersionDetector.detectVersion(f1);
            assert "4.0.4".equals(v1) : "Expected 4.0.4 for test__1_.blend, got " + v1;
            System.out.printf("[%s -> v%s] ", f1.getName(), v1);
        }

        File f2 = new File("uploads/JOB_1788610035785_ourdemo.blend");
        if (f2.exists()) {
            String v2 = BlenderVersionDetector.detectVersion(f2);
            assert "5.1.0".equals(v2) : "Expected 5.1.0 for ourdemo.blend, got " + v2;
            System.out.printf("[%s -> v%s] ", f2.getName(), v2);
        }

        System.out.println("OK!");
    }

    private static void testCompatibilityRules() {
        System.out.print("[TEST 4] Version Compatibility Rules... ");

        // Higher major can open lower major
        assert BlenderVersionDetector.isCompatible("5.2.1", "4.0.4") : "Expected 5.2.1 compatible with 4.0.4";
        assert BlenderVersionDetector.isCompatible("4.2.0", "3.4.0") : "Expected 4.2.0 compatible with 3.4.0";

        // Same major, higher or equal minor
        assert BlenderVersionDetector.isCompatible("4.2.0", "4.0.4") : "Expected 4.2.0 compatible with 4.0.4";
        assert BlenderVersionDetector.isCompatible("4.2.0", "4.2.0") : "Expected 4.2.0 compatible with 4.2.0";

        // Lower major cannot open higher major
        assert !BlenderVersionDetector.isCompatible("3.6.0", "4.2.0") : "Expected 3.6.0 NOT compatible with 4.2.0";
        assert !BlenderVersionDetector.isCompatible("4.0.4", "5.1.0") : "Expected 4.0.4 NOT compatible with 5.1.0";

        System.out.println("OK!");
    }

    private static void testJobMetadataDTOIntegration() {
        System.out.print("[TEST 5] JobMetadata DTO Injection & Payload Carrier... ");

        BlenderJobMetadata metadata = new BlenderJobMetadata("4.2.0", "CYCLES", "1920x1080", "PNG");
        TaskAssignmentPayload payload = new TaskAssignmentPayload(
            "JOB_100", "TASK_001", "BLENDER", "http://127.0.0.1:8081/scene.blend", "1-25", "CYCLES", metadata
        );

        assert "4.2.0".equals(payload.getRequiredBlenderVersion()) : "Failed payload required version";
        assert payload.getMetadata() != null : "Payload metadata null";
        assert "CYCLES".equals(payload.getMetadata().getRenderEngine()) : "Failed engine in metadata";

        System.out.println("OK! (Carrier DTO verified: " + payload.getRequiredBlenderVersion() + ")");
    }
}
