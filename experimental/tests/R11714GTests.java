// SPDX-License-Identifier: GPL-3.0-or-later
// R117.1.4G offline tests: Experimental Host GPU/Core Animation env allowlist.
package dev.idroid.panel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class R11714GTests {
    private static int total = 0, failed = 0;

    private static void check(String name, boolean ok, String detail) {
        ++total;
        if (ok) System.out.println("TEST " + name + " PASS " + (detail == null ? "" : detail));
        else { ++failed; System.out.println("TEST " + name + " FAIL " + (detail == null ? "" : detail)); }
    }

    public static void main(String[] args) {
        List<String> gpu = new ArrayList<String>(Arrays.asList(
                "--gpu", "/data/user/0/org.f18droid.panel.preview/files/ios18/experimental-test-home/gpu/gpu.sock",
                "--system-env", "CA_DISABLE_PRECOMPILED_PIPELINES=1",
                "--system-env", "CA_DISABLE_COMPRESSED_CG_IMAGES=1",
                "--system-env", "RB_DISABLE_GPU=1",
                "--system-env", "CA_DISABLE_COMPUTE_BLUR=1",
                "--system-env", "CA_DISABLE_BACKDROP_COMPUTE=1",
                "--refresh", "2"));
        List<String> out = Kernel.experimentalGpuOptions(gpu);
        int envPairs = 0;
        boolean gpuSocket = false, refresh = false;
        for (int i = 0; i + 1 < out.size(); i++) {
            if ("--system-env".equals(out.get(i))) envPairs++;
            if ("--gpu".equals(out.get(i))) gpuSocket = true;
            if ("--refresh".equals(out.get(i))) refresh = true;
        }
        check("TestExperimentalGpuSystemEnvApprovedPassThroughTest",
                out.size() == gpu.size() && envPairs == 5 && gpuSocket && refresh,
                "size=" + out.size() + " envPairs=" + envPairs + " gpu=" + gpuSocket + " refresh=" + refresh);

        List<String> hostile = new ArrayList<String>(Arrays.asList(
                "--gpu", "/g",
                "--system-env", "DYLD_INSERT_LIBRARIES=/x",
                "--system-env", "-e",
                "--system-env", "CA_DISABLE_PRECOMPILED_PIPELINES=0",
                "--system-env",
                "--bluetooth-socket", "/should/not/appear"));
        List<String> filt = Kernel.experimentalGpuOptions(hostile);
        boolean noEnv = true, noBad = true;
        for (String s : filt) {
            if ("--system-env".equals(s)) noEnv = false;
            if (s.contains("DYLD") || s.contains("bluetooth") || s.equals("-e")) noBad = false;
        }
        check("TestExperimentalGpuSystemEnvUnknownDroppedTest", noEnv && noBad && filt.size() == 2,
                "filtered=" + filt);

        check("TestR11714GBuildIdentityTest",
                ApprovedBuildHashes.TEST_KEY_BUILD
                        && ApprovedBuildHashes.VERSION_CODE == 1220
                        && "r117.1.4G-exp22g100-test".equals(ApprovedBuildHashes.VERSION_NAME)
                        && !ApprovedBuildHashes.OWNER_KEY_CONFIGURED
                        && ApprovedBuildHashes.AUTHORIZATION_PUBLIC_KEY_HEX.isEmpty()
                        && !ApprovedBuildHashes.PRODUCTION_H4_GATE
                        && !ApprovedBuildHashes.EXPERIMENTAL_H4_DEFAULT
                        && ApprovedBuildHashes.TEST_DEPLOYMENT_PUBLIC_KEY_HEX.length() == 64
                        && !ApprovedBuildHashes.TEST_DEPLOYMENT_PUBLIC_KEY_HEX.equals(
                                "9b421dd5c331447e0267031c159d586d979960b6a2673a101ad7a8f5ede85488"),
                "1220 TEST_KEY_BUILD; new test key; owner/H4/Transport false");

        System.out.println("R11714G_HOST total=" + total + " passed=" + (total - failed)
                + " failed=" + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}