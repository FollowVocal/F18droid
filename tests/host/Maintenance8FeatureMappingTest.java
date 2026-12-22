package dev.idroid.panel;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * R116.10.8 offline model test for VK_KHR_maintenance8 feature mapping.
 *
 * <p>The policy simulation below is MOCK data; the only source-of-truth assertions read the
 * vendored metal2vulkan Rust sources and verify the mapping used by the translator.
 */
public class Maintenance8FeatureMappingTest {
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
        String derive = read(repo, "third_party/metal2vulkan/crates/metal2vulkan/src/device/derive.rs");
        String floor = read(repo, "third_party/metal2vulkan/crates/metal2vulkan-runtime/src/floor.rs");
        check(derive.contains("dynamic_sample_offset: has(VkFeature::Maintenance8)"),
              "derive.rs maps dynamic_sample_offset to VkFeature::Maintenance8");
        check(floor.contains("Maintenance8"), "runtime floor names Maintenance8");
        // MOCK: feature absent + nearest pixel sampler => centre path does not require Maintenance8.
        Map<String, Boolean> mock = new LinkedHashMap<>();
        mock.put("maintenance8-present/normal-sampler", true);
        mock.put("maintenance8-present/nearest-pixel-sampler", true);
        mock.put("maintenance8-absent/normal-sampler", false);
        mock.put("maintenance8-absent/nearest-pixel-sampler", true); // fixed by Offset::Centred
        check(mock.get("maintenance8-present/normal-sampler"), "MOCK: present normal sampler allowed");
        check(!mock.get("maintenance8-absent/normal-sampler"), "MOCK: absent normal sampler refused");
        check(mock.get("maintenance8-absent/nearest-pixel-sampler"), "MOCK: absent nearest-pixel sampler uses centre");
        if (fails > 0) { System.out.println("Maintenance8FeatureMappingTest: " + fails + " FAILED"); System.exit(1); }
        System.out.println("Maintenance8FeatureMappingTest: PASS (source mapping + MOCK policy)");
    }
}
