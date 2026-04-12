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
 * End-to-end benchmark using a bundled minimal test circuit (x * x == y).
 * Reports WASM load, AOT compile, SRS init, prove, and verify metrics.
 */
class UltraHonkBenchmarkTest {

    private static final Path CRS_DIR = Path.of(System.getProperty("user.home"), ".bb-crs");

    static boolean crsAvailable() {
        return Files.exists(CRS_DIR.resolve("bn254_g1.dat"))
            && Files.exists(CRS_DIR.resolve("bn254_g2.dat"));
    }

    private static Path extractFixture(String resource) throws Exception {
        Path tmp = Files.createTempFile("bench-", "-" + resource);

        try (InputStream is = UltraHonkBenchmarkTest.class.getResourceAsStream("/" + resource)) {
            assertNotNull(is, resource + " fixture missing");

            Files.copy(is, tmp, StandardCopyOption.REPLACE_EXISTING);
        }

        return tmp;
    }

    @Test
    @EnabledIf("crsAvailable")
    void benchmarkProveAndVerify() throws Exception {
        Path circuitJson = extractFixture("test_circuit.json");

        Path witnessGz = extractFixture("test_circuit.gz");

        System.out.println("=== bb-ultrahonk-java benchmark ===");

        long t0 = System.nanoTime();

        try (UltraHonk honk = UltraHonk.create()) {
            long wasmMs = (System.nanoTime() - t0) / 1_000_000;

            System.out.println("WASM load + AOT: " + wasmMs + " ms");

            CircuitLoader circuit = CircuitLoader.load(circuitJson);

            System.out.println("ACIR size:       " + circuit.rawBytecode().length + " bytes");

            t0 = System.nanoTime();

            honk.initSrs(1024);

            long srsMs = (System.nanoTime() - t0) / 1_000_000;

            System.out.println("SRS init:        " + srsMs + " ms (1024 pts)");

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

            System.out.println("VK:              " + vkBytes.length + " bytes");

            t0 = System.nanoTime();

            boolean valid = honk.verify(vkBytes, publicInputs, proof);

            long verifyMs = (System.nanoTime() - t0) / 1_000_000;

            System.out.println("Verify:          " + verifyMs + " ms");

            assertTrue(valid, "Proof must verify");

            Runtime rt = Runtime.getRuntime();

            long heapMb = (rt.totalMemory() - rt.freeMemory()) / 1024 / 1024;

            System.out.println("JVM heap:        " + heapMb + " MB");
        }
    }
}
