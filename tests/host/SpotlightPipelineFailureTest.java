package dev.idroid.panel;

/**
 * R116.10.8 offline test model for Spotlight MPS pipeline failure propagation.
 * The state machine here is MOCK; the source check verifies the host keeps failure distinct.
 */
public class SpotlightPipelineFailureTest {
    static int fails = 0;
    static void check(boolean c, String what) {
        if (!c) { System.out.println("FAIL " + what); fails++; }
        else System.out.println("ok " + what);
    }
    // MOCK: pipeline status 1 must propagate as failure; no fabricated success.
    static String spotlightResult(boolean maintenance8, boolean nearestPixelSampler, boolean usesCentreFix) {
        boolean requiresMaintenance8 = !maintenance8 && (!nearestPixelSampler || !usesCentreFix);
        return requiresMaintenance8 ? "STATUS_1_REFUSED" : "PIPELINE_CREATED";
    }
    public static void main(String[] args) {
        check(spotlightResult(false, true, true).equals("PIPELINE_CREATED"),
              "MOCK: DEV-B no-Maintenance8 + nearest pixel sampler + centre fix creates pipeline");
        check(spotlightResult(false, true, false).equals("STATUS_1_REFUSED"),
              "MOCK: pre-fix path refuses and propagates failure");
        check(spotlightResult(true, true, true).equals("PIPELINE_CREATED"),
              "MOCK: Maintenance8 device also creates pipeline");
        check(!spotlightResult(false, true, false).equals("PIPELINE_CREATED"),
              "MOCK: no fabricated success on refusal");
        if (fails > 0) { System.out.println("SpotlightPipelineFailureTest: " + fails + " FAILED"); System.exit(1); }
        System.out.println("SpotlightPipelineFailureTest: PASS (MOCK failure propagation)");
    }
}
