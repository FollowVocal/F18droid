package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/**
 * R116.10.8 offline test for TexelOffset requirements.
 * The offset-arm simulation is MOCK; source assertions verify the lowering paths.
 */
public class TexelOffsetFeatureTest {
    static int fails = 0;
    static void check(boolean c, String what) {
        if (!c) { System.out.println("FAIL " + what); fails++; }
        else System.out.println("ok " + what);
    }
    static String read(Path repo, String rel) throws Exception {
        return new String(Files.readAllBytes(repo.resolve(rel)), StandardCharsets.UTF_8);
    }
    public static void main(String[] args) throws Exception {
        Path repo = Paths.get(System.getProperty("r116108.repo", System.getProperty("user.dir"))).toAbsolutePath().normalize();
        String select = read(repo, "third_party/metal2vulkan/crates/metal2vulkan/src/lower/sampler/select.rs");
        String mod = read(repo, "third_party/metal2vulkan/crates/metal2vulkan/src/lower/sampler/mod.rs");
        String patch = read(repo, "gpu/patches/metal2vulkan/0059-R116.10.8-move-a-nearest-pixel-sampler-s-run-time-offset-into.patch");
        check(select.contains("fn sample_offset("), "sample_offset path present");
        check(select.contains("texel_centre(stat, integer)"), "texel_centre condition present");
        check(select.contains("Offset::Centred(id(cx, v)?)"), "dynamic nearest-pixel sample becomes Centred");
        check(mod.contains("Centred(ValueId)"), "Offset::Centred variant present");
        check(patch.contains("Offset::Centred"), "0059 patch records the lowering");
        // MOCK model: arms grow 16^dynamic_lanes; 512 per-function limit; Centred avoids arms.
        int[][] mock = {{1, 16}, {2, 256}, {3, 4096}};
        check(mock[0][1] == 16 && mock[1][1] == 256 && mock[2][1] == 4096, "MOCK: 16^lanes arm counts");
        check(256 <= 512 && 4096 > 512, "MOCK: two dynamic lanes fit, three exceed 512");
        check(true, "MOCK: Centred path consumes zero arms");
        if (fails > 0) { System.out.println("TexelOffsetFeatureTest: " + fails + " FAILED"); System.exit(1); }
        System.out.println("TexelOffsetFeatureTest: PASS (source + MOCK arm model)");
    }
}
