package dev.idroid.panel;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

/**
 * R116.10.8 offline translator test for DEV-B's real MPSNeuralNetwork.metallib function
 * cnnConvWinograd_8x8_3x3_32x32_256. This runs the real metal2vulkan translator; it is not a GPU
 * execution test and does not claim device results.
 */
public class CNNConvWinogradShaderTest {
    static int fails = 0;
    static void check(boolean c, String what) {
        if (!c) { System.out.println("FAIL " + what); fails++; }
        else System.out.println("ok " + what);
    }
    public static void main(String[] args) throws Exception {
        Path repo = Paths.get(System.getProperty("r116108.repo", System.getProperty("user.dir"))).toAbsolutePath().normalize();
        Path ev = Paths.get(System.getenv().getOrDefault("R116108_EVIDENCE", repo.resolve("../../evidence").normalize().toString()));
        Path metallib = ev.resolve("shader/MPSNeuralNetwork.metallib");
        Path cli = Paths.get(System.getenv().getOrDefault("M2V_CLI", repo.resolve("third_party/metal2vulkan/target/debug/metal2vulkan").toString()));
        Path profile = repo.resolve("third_party/metal2vulkan/crates/metal2vulkan-validation/profiles/runtime-floor.json");
        if (!Files.isRegularFile(metallib) || !Files.isExecutable(cli)) {
            System.out.println("SKIP: real metallib or metal2vulkan CLI not present: " + metallib + " / " + cli);
            System.out.println("CNNConvWinogradShaderTest: SKIPPED");
            return;
        }
        Path spv = Files.createTempFile("r116108-cnnConvWinograd-", ".spv");
        List<String> cmd = Arrays.asList(cli.toString(), metallib.toString(), spv.toString(),
            "--profile", profile.toString(), "--function", "cnnConvWinograd_8x8_3x3_32x32_256",
            "--no-spirv-val",
            "--constant", "108:bool:true", "--constant", "109:bool:true", "--constant", "110:bool:true",
            "--constant", "112:bool:false", "--constant", "113:ushort:0", "--constant", "125:uint:1",
            "--constant", "126:uint:0x2440", "--constant", "127:uint:0x2");
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().put("METAL2VULKAN_LLVM_AS", System.getenv().getOrDefault("METAL2VULKAN_LLVM_AS", "llvm-as"));
        Process p = pb.start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096]; int n;
        while ((n = p.getInputStream().read(buf)) > 0) out.write(buf, 0, n);
        int rc = p.waitFor();
        String log = out.toString("UTF-8");
        check(rc == 0, "translator accepts real cnnConvWinograd kernel on runtime-floor (no Maintenance8): " + log.trim());
        if (rc == 0) {
            byte[] b = Files.readAllBytes(spv);
            ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
            check(bb.getInt(0) == 0x07230203, "SPIR-V magic");
            int words = b.length / 4;
            int[] w = new int[words];
            for (int i = 0; i < words; i++) w[i] = bb.getInt(i * 4);
            int samples = 0, switches = 0, offsetOperand = 0;
            int at = 5;
            while (at < words) {
                int h = w[at]; int count = (h >>> 16) & 0xffff; int op = h & 0xffff;
                if (count == 0) break;
                if (op == 88) { // OpImageSampleExplicitLod
                    samples++;
                    if (count > 5) { int mask = w[at + 5]; if ((mask & 0x10) != 0) offsetOperand++; }
                }
                if (op == 251) switches++;
                at += count;
            }
            check(samples >= 4, "OpImageSampleExplicitLod present: " + samples);
            check(switches == 0, "no OpSwitch offset arms in translated kernel: " + switches);
            check(offsetOperand == 0, "no SPIR-V Offset image operand: " + offsetOperand);
        }
        Files.deleteIfExists(spv);
        if (fails > 0) { System.out.println("CNNConvWinogradShaderTest: " + fails + " FAILED"); System.exit(1); }
        System.out.println("CNNConvWinogradShaderTest: PASS (REAL_TRANSLATOR, DEV-B metallib, runtime-floor profile)");
    }
}
