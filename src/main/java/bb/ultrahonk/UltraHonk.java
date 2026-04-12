package bb.ultrahonk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.zip.GZIPInputStream;

/**
 * High-level UltraHonk prover and verifier.
 *
 * <p>Wraps {@link BarretenbergWasm} and {@link CrsLoader} into a fluent API
 * for the common case: load a compiled Noir circuit and a witness, generate
 * a proof, and verify it. For advanced use cases or custom WebAssembly hosts,
 * use {@link BarretenbergWasm} directly.
 *
 * <p>Example:
 * <pre>{@code
 * try (UltraHonk honk = UltraHonk.create()) {
 *     honk.initSrs(1 << 18);
 *
 *     Map<String, Object> result = honk.prove(circuitJsonPath, witnessGzPath);
 *
 *     byte[][] proof        = (byte[][]) result.get("proof");
 *     byte[][] publicInputs = (byte[][]) result.get("public_inputs");
 *     byte[]   vkBytes      = (byte[]) ((Map<?, ?>) result.get("vk")).get("bytes");
 *
 *     boolean valid = honk.verify(vkBytes, publicInputs, proof);
 * }
 * }</pre>
 *
 * <p><b>Thread safety:</b> instances are not thread-safe. Use one instance
 * per thread.
 */
public final class UltraHonk implements AutoCloseable {

    private final BarretenbergWasm wasm;

    private final CrsLoader crsLoader;

    private UltraHonk(BarretenbergWasm wasm, CrsLoader crsLoader) {
        this.wasm = wasm;
        this.crsLoader = crsLoader;
    }

    /** Create with the default CRS cache directory ({@code ~/.bb-crs/}). */
    public static UltraHonk create() throws IOException {
        return new UltraHonk(BarretenbergWasm.create(), new CrsLoader());
    }

    /** Create with a custom CRS cache directory. */
    public static UltraHonk create(Path crsCacheDir) throws IOException {
        return new UltraHonk(BarretenbergWasm.create(), new CrsLoader(crsCacheDir));
    }

    /**
     * Initialize BN254 SRS. Must be called once before proving.
     *
     * @param numPoints number of G1 points (>= circuit subgroup size)
     * @throws IOException if CRS cannot be loaded
     */
    public void initSrs(int numPoints) throws IOException {
        crsLoader.initSrs(wasm, numPoints);
    }

    /**
     * Prove a circuit (poseidon2 oracle hash).
     *
     * @param circuitJsonPath compiled circuit JSON
     * @param witnessGzPath   witness .gz from nargo execute
     * @return result map with "proof", "public_inputs", "vk" keys
     * @throws IOException if files cannot be read or proving fails
     */
    public Map<String, Object> prove(Path circuitJsonPath, Path witnessGzPath) throws IOException {
        CircuitLoader circuit = CircuitLoader.load(circuitJsonPath);

        byte[] acir = circuit.rawBytecode();

        byte[] witness = decompressGz(witnessGzPath);

        return wasm.circuitProve(acir, witness, "poseidon2");
    }

    /**
     * Prove with keccak oracle hash (for EVM verification).
     */
    public Map<String, Object> proveKeccak(Path circuitJsonPath, Path witnessGzPath) throws IOException {
        CircuitLoader circuit = CircuitLoader.load(circuitJsonPath);

        byte[] acir = circuit.rawBytecode();

        byte[] witness = decompressGz(witnessGzPath);

        return wasm.circuitProve(acir, witness, "keccak");
    }

    /**
     * Prove from raw bytes.
     */
    public Map<String, Object> prove(byte[] acirBytecode, byte[] witness) throws IOException {
        return wasm.circuitProve(acirBytecode, witness, "poseidon2");
    }

    /**
     * Verify a proof (poseidon2).
     */
    public boolean verify(byte[] vk, byte[][] publicInputs, byte[][] proof) throws IOException {
        return wasm.circuitVerify(vk, publicInputs, proof, "poseidon2");
    }

    /**
     * Verify a proof (keccak/EVM).
     */
    public boolean verifyKeccak(byte[] vk, byte[][] publicInputs, byte[][] proof) throws IOException {
        return wasm.circuitVerify(vk, publicInputs, proof, "keccak");
    }

    /**
     * Compute verification key without proving.
     */
    public Map<String, Object> computeVk(Path circuitJsonPath) throws IOException {
        CircuitLoader circuit = CircuitLoader.load(circuitJsonPath);

        byte[] acir = circuit.rawBytecode();

        return wasm.circuitComputeVk(acir, "poseidon2");
    }

    /** Returns the underlying WASM runtime. */
    public BarretenbergWasm wasm() {
        return wasm;
    }

    @Override
    public void close() {
        wasm.close();
    }

    private static byte[] decompressGz(Path gzPath) throws IOException {
        Objects.requireNonNull(gzPath, "gzPath");

        try (GZIPInputStream gis = new GZIPInputStream(Files.newInputStream(gzPath))) {
            return gis.readAllBytes();
        }
    }
}
