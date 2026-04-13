package bb.ultrahonk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Heavy end-to-end benchmark using the SOD validate circuit (SHA-256 over DG13
 * + brainpoolP384r1 ECDSA + Poseidon2 binding). Reports WASM load, AOT compile,
 * SRS init, prove, and verify metrics for a realistic ePassport workload of
 * ~261k UltraHonk gates.
 */
class SodValidateBenchmarkTest {

    private static final Path CRS_DIR = Path.of(System.getProperty("user.home"), ".bb-crs");

    private static final int SRS_POINTS = 1 << 19;

    static boolean crsAvailable() {
        return Files.exists(CRS_DIR.resolve("bn254_g1.dat"))
            && Files.exists(CRS_DIR.resolve("bn254_g2.dat"));
    }

    private static Path extractFixture(String resource) throws Exception {
        Path tmp = Files.createTempFile("bench-sod-", "-" + resource);

        try (InputStream is = SodValidateBenchmarkTest.class.getResourceAsStream("/" + resource)) {
            assertNotNull(is, resource + " fixture missing");

            Files.copy(is, tmp, StandardCopyOption.REPLACE_EXISTING);
        }

        return tmp;
    }

    @Test
    @EnabledIf("crsAvailable")
    void benchmarkSodValidateProveAndVerify() throws Exception {
        Path circuitJson = extractFixture("sod_validate_circuit.json");

        Path witnessGz = extractFixture("sod_validate_circuit.gz");

        System.out.println("=== bb-ultrahonk-java-wasm SOD validate benchmark ===");

        long t0 = System.nanoTime();

        try (UltraHonk honk = UltraHonk.create()) {
            long wasmMs = (System.nanoTime() - t0) / 1_000_000;

            System.out.println("WASM load + AOT: " + wasmMs + " ms");

            CircuitLoader circuit = CircuitLoader.load(circuitJson);

            System.out.println("ACIR size:       " + circuit.rawBytecode().length + " bytes");

            t0 = System.nanoTime();

            honk.initSrs(SRS_POINTS);

            long srsMs = (System.nanoTime() - t0) / 1_000_000;

            System.out.println("SRS init:        " + srsMs + " ms (" + SRS_POINTS + " pts)");

            t0 = System.nanoTime();

            Map<String, Object> result = honk.prove(circuitJson, witnessGz);

            long proveMs = (System.nanoTime() - t0) / 1_000_000;

            assertNotNull(result);

            System.out.println("Prove:           " + proveMs + " ms");

            byte[][] proof = (byte[][]) result.get("proof");

            byte[][] publicInputs = (byte[][]) result.get("public_inputs");

            @SuppressWarnings("unchecked")
            Map<String, Object> vkMap = (Map<String, Object>) result.get("vk");

            byte[] vkBytes = (byte[]) vkMap.get("bytes");

            System.out.println("Proof:           " + proof.length + " field elements");

            System.out.println("Public inputs:   " + publicInputs.length + " field elements");

            System.out.println("VK:              " + vkBytes.length + " bytes");

            t0 = System.nanoTime();

            boolean valid = honk.verify(vkBytes, publicInputs, proof);

            long verifyMs = (System.nanoTime() - t0) / 1_000_000;

            System.out.println("Verify:          " + verifyMs + " ms");

            assertTrue(valid, "SOD validate proof must verify");

            Runtime rt = Runtime.getRuntime();

            long heapMb = (rt.totalMemory() - rt.freeMemory()) / 1024 / 1024;

            System.out.println("JVM heap:        " + heapMb + " MB");
        }
    }
}
