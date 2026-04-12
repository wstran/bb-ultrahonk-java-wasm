package bb.ultrahonk;

import com.dylibso.chicory.compiler.InterpreterFallback;
import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.ByteBufferMemory;
import com.dylibso.chicory.runtime.ExportFunction;
import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.ImportMemory;
import com.dylibso.chicory.runtime.ImportValues;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Memory;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.MemoryLimits;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.ValType;

import org.msgpack.core.MessageBufferPacker;
import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;
import org.msgpack.value.Value;
import org.msgpack.value.ValueFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Low-level WebAssembly runtime for the Barretenberg cryptography library.
 *
 * <p>Loads {@code barretenberg.wasm} via Chicory's ahead-of-time compiler,
 * which translates the WebAssembly module to JVM bytecode at load time.
 * All proving system operations are dispatched through the single
 * {@code bbapi()} export using the MessagePack RPC protocol that Barretenberg
 * defines for its host bindings.
 *
 * <p>This class is the foundation for {@link UltraHonk}; most callers should
 * use the high-level API instead of working with this runtime directly.
 *
 * <p><b>Thread safety:</b> instances are not thread-safe. Use one runtime per
 * thread, or guard access with external synchronization.
 */
public final class BarretenbergWasm implements AutoCloseable {

    private static final int SCRATCH_SIZE = 8 * 1024 * 1024;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final Instance instance;

    private final Memory memory;

    private final ExportFunction bbapiFn;

    private final ExportFunction bbmallocFn;

    private final ExportFunction bbfreeFn;

    private final int inputScratch;

    private final int outputScratch;

    private BarretenbergWasm(Instance instance) {
        this.instance = instance;
        this.memory = instance.memory();
        this.bbapiFn = instance.export("bbapi");
        this.bbmallocFn = instance.export("bbmalloc");
        this.bbfreeFn = instance.export("bbfree");
        this.inputScratch = bbmalloc(SCRATCH_SIZE);
        this.outputScratch = bbmalloc(SCRATCH_SIZE);
    }

    /**
     * Create a runtime by loading the bundled Barretenberg WebAssembly module
     * from the classpath and ahead-of-time compiling it to JVM bytecode.
     *
     * <p>The compilation is performed once per runtime and takes a few seconds
     * for the bundled module. Cache and reuse the resulting instance whenever
     * possible.
     *
     * @return initialized runtime
     * @throws IOException if the bundled module cannot be loaded
     */
    public static BarretenbergWasm create() throws IOException {
        try (InputStream is = BarretenbergWasm.class.getResourceAsStream("/barretenberg.wasm")) {
            if (is == null) {
                throw new IOException("barretenberg.wasm not found on classpath");
            }

            return loadFromBytes(is.readAllBytes());
        }
    }

    /**
     * Create a runtime from a Barretenberg WebAssembly file on disk.
     *
     * @param wasmPath path to a single-threaded {@code barretenberg.wasm}
     * @return initialized runtime
     * @throws IOException if the file cannot be read
     */
    public static BarretenbergWasm load(Path wasmPath) throws IOException {
        return loadFromBytes(Files.readAllBytes(Objects.requireNonNull(wasmPath, "wasmPath")));
    }

    /**
     * Create a runtime from raw Barretenberg WebAssembly bytes.
     *
     * @param wasmBytes raw {@code .wasm} binary content
     * @return initialized runtime
     */
    public static BarretenbergWasm loadFromBytes(byte[] wasmBytes) {
        Objects.requireNonNull(wasmBytes, "wasmBytes");

        WasmModule module = Parser.parse(wasmBytes);

        Function<Instance, com.dylibso.chicory.runtime.Machine> machineFactory =
            MachineFactoryCompiler.builder(module)
                .withInterpreterFallback(InterpreterFallback.WARN)
                .compile();

        ImportValues imports = ImportValues.builder()
            .addMemory(new ImportMemory("env", "memory",
                new ByteBufferMemory(new MemoryLimits(32, 32767))))
            .addFunction(hostFunctions())
            .build();

        Instance instance = Instance.builder(module)
            .withImportValues(imports)
            .withMachineFactory(machineFactory)
            .withInitialize(true)
            .withStart(true)
            .build();

        // Explicit _initialize call required for Barretenberg's WASI table setup
        instance.export("_initialize").apply();

        return new BarretenbergWasm(instance);
    }

    /**
     * Initialize BN254 SRS.
     *
     * @param g1Points raw G1 points data (64 bytes per point)
     * @param numPoints number of G1 points loaded (must be positive)
     * @param g2Point raw G2 point data (128 bytes)
     */
    public void initSrs(byte[] g1Points, int numPoints, byte[] g2Point) throws IOException {
        Objects.requireNonNull(g1Points, "g1Points");

        Objects.requireNonNull(g2Point, "g2Point");

        if (numPoints <= 0) {
            throw new IllegalArgumentException("numPoints must be positive: " + numPoints);
        }

        byte[] cmd = packCommand("SrsInitSrs", Map.of(
            "points_buf", ValueFactory.newBinary(g1Points),
            "num_points", ValueFactory.newInteger(numPoints),
            "g2_point", ValueFactory.newBinary(g2Point)
        ));

        byte[] resp = bbapi(cmd);

        checkResponse(resp, "SrsInitSrsResponse");
    }

    /**
     * Initialize SRS from local CRS data files.
     *
     * @param g1Path path to bn254_g1.dat
     * @param g2Path path to bn254_g2.dat
     * @param numPoints number of G1 points to load (must be positive)
     */
    public void initSrsFromFiles(Path g1Path, Path g2Path, int numPoints) throws IOException {
        if (numPoints <= 0) {
            throw new IllegalArgumentException("numPoints must be positive: " + numPoints);
        }

        byte[] g1;

        try (InputStream is = Files.newInputStream(g1Path)) {
            g1 = is.readNBytes(numPoints * 64);
        }

        initSrs(g1, numPoints, Files.readAllBytes(g2Path));
    }

    /**
     * Prove a circuit.
     *
     * @param acirBytecode raw decompressed ACIR bytecode
     * @param witness raw decompressed witness bytes
     * @param oracleHash "poseidon2" or "keccak"
     * @return result map with "proof", "public_inputs", "vk"
     */
    public Map<String, Object> circuitProve(byte[] acirBytecode, byte[] witness, String oracleHash) throws IOException {
        Objects.requireNonNull(acirBytecode, "acirBytecode");

        Objects.requireNonNull(witness, "witness");

        Map<String, Value> circuit = new HashMap<>();

        circuit.put("name", ValueFactory.newString("circuit"));

        circuit.put("bytecode", ValueFactory.newBinary(acirBytecode));

        circuit.put("verification_key", ValueFactory.newBinary(new byte[0]));

        Map<String, Value> cmd = new HashMap<>();

        cmd.put("circuit", ValueFactory.newMap(toValueMap(circuit)));

        cmd.put("witness", ValueFactory.newBinary(witness));

        cmd.put("settings", packSettings(oracleHash));

        byte[] resp = bbapi(packCommand("CircuitProve", cmd));

        return parseResponse(resp, "CircuitProveResponse");
    }

    /**
     * Verify a proof.
     *
     * @param vk verification key bytes
     * @param publicInputs public inputs (array of 32-byte field elements)
     * @param proof proof (array of 32-byte field elements)
     * @param oracleHash "poseidon2" or "keccak"
     * @return true if valid
     */
    public boolean circuitVerify(byte[] vk, byte[][] publicInputs, byte[][] proof, String oracleHash) throws IOException {
        Objects.requireNonNull(vk, "vk");

        Objects.requireNonNull(publicInputs, "publicInputs");

        Objects.requireNonNull(proof, "proof");

        Value[] pubArr = new Value[publicInputs.length];

        for (int i = 0; i < publicInputs.length; i++) {
            pubArr[i] = ValueFactory.newBinary(publicInputs[i]);
        }

        Value[] proofArr = new Value[proof.length];

        for (int i = 0; i < proof.length; i++) {
            proofArr[i] = ValueFactory.newBinary(proof[i]);
        }

        Map<String, Value> cmd = new HashMap<>();

        cmd.put("verification_key", ValueFactory.newBinary(vk));

        cmd.put("public_inputs", ValueFactory.newArray(pubArr));

        cmd.put("proof", ValueFactory.newArray(proofArr));

        cmd.put("settings", packSettings(oracleHash));

        byte[] resp = bbapi(packCommand("CircuitVerify", cmd));

        Map<String, Object> result = parseResponse(resp, "CircuitVerifyResponse");

        Object verified = result.get("verified");

        return verified instanceof Boolean && (Boolean) verified;
    }

    /**
     * Compute verification key for a circuit.
     *
     * @param acirBytecode raw decompressed ACIR bytecode
     * @param oracleHash "poseidon2" or "keccak"
     * @return result map with VK data
     */
    public Map<String, Object> circuitComputeVk(byte[] acirBytecode, String oracleHash) throws IOException {
        Objects.requireNonNull(acirBytecode, "acirBytecode");

        Map<String, Value> circuit = new HashMap<>();

        circuit.put("name", ValueFactory.newString("circuit"));

        circuit.put("bytecode", ValueFactory.newBinary(acirBytecode));

        circuit.put("verification_key", ValueFactory.newBinary(new byte[0]));

        Map<String, Value> cmd = new HashMap<>();

        cmd.put("circuit", ValueFactory.newMap(toValueMap(circuit)));

        cmd.put("settings", packSettings(oracleHash));

        byte[] resp = bbapi(packCommand("CircuitComputeVk", cmd));

        return parseResponse(resp, "CircuitComputeVkResponse");
    }

    /** Allocate memory in the WASM heap. */
    public int bbmalloc(int size) {
        return (int) (bbmallocFn.apply(size)[0] & 0xFFFFFFFFL);
    }

    /** Free WASM heap memory. */
    public void bbfree(int ptr) {
        bbfreeFn.apply(ptr);
    }

    /** Returns the WASM linear memory. */
    public Memory memory() {
        return memory;
    }

    @Override
    public void close() {
        try { bbfree(inputScratch); } catch (Exception ignored) {}

        try { bbfree(outputScratch); } catch (Exception ignored) {}
    }

    private byte[] bbapi(byte[] msgpackInput) {
        int inputPtr;

        boolean heapAllocated = msgpackInput.length > SCRATCH_SIZE;

        if (heapAllocated) {
            inputPtr = bbmalloc(msgpackInput.length);
        } else {
            inputPtr = inputScratch;
        }

        memory.write(inputPtr, msgpackInput);

        int outputPtrLoc = outputScratch;

        int outputSizeLoc = outputScratch + 4;

        int scratchDataPtr = outputScratch + 8;

        int scratchDataSize = SCRATCH_SIZE - 8;

        memory.writeI32(outputPtrLoc, scratchDataPtr);

        memory.writeI32(outputSizeLoc, scratchDataSize);

        bbapiFn.apply(inputPtr, msgpackInput.length, outputPtrLoc, outputSizeLoc);

        if (heapAllocated) {
            bbfree(inputPtr);
        }

        int resultPtr = memory.readInt(outputPtrLoc);

        int resultSize = memory.readInt(outputSizeLoc);

        byte[] result = memory.readBytes(resultPtr, resultSize);

        if (resultPtr != scratchDataPtr) {
            bbfree(resultPtr);
        }

        return result;
    }

    private static HostFunction[] hostFunctions() {
        return new HostFunction[] {
            new HostFunction(
                "env", "logstr",
                FunctionType.of(new ValType[] { ValType.I32 }, new ValType[] {}),
                (inst, args) -> {
                    try {
                        System.err.println("[bb] " + inst.memory().readCString((int) args[0]));
                    } catch (Exception ignored) {}

                    return null;
                }
            ),

            new HostFunction(
                "env", "throw_or_abort_impl",
                FunctionType.of(new ValType[] { ValType.I32 }, new ValType[] {}),
                (inst, args) -> {
                    String msg;

                    try {
                        msg = inst.memory().readCString((int) args[0]);
                    } catch (Exception e) {
                        msg = "unknown";
                    }

                    throw new RuntimeException("bb abort: " + msg);
                }
            ),

            new HostFunction(
                "env", "env_hardware_concurrency",
                FunctionType.of(new ValType[] {}, new ValType[] { ValType.I32 }),
                (inst, args) -> new long[] { 1 }
            ),

            new HostFunction(
                "wasi_snapshot_preview1", "random_get",
                FunctionType.of(new ValType[] { ValType.I32, ValType.I32 }, new ValType[] { ValType.I32 }),
                (inst, args) -> {
                    byte[] random = new byte[(int) args[1]];

                    SECURE_RANDOM.nextBytes(random);

                    inst.memory().write((int) args[0], random);

                    return new long[] { 0 };
                }
            ),

            new HostFunction(
                "wasi_snapshot_preview1", "clock_time_get",
                FunctionType.of(new ValType[] { ValType.I32, ValType.I64, ValType.I32 }, new ValType[] { ValType.I32 }),
                (inst, args) -> {
                    inst.memory().writeLong((int) args[2], System.nanoTime());

                    return new long[] { 0 };
                }
            ),

            new HostFunction(
                "wasi_snapshot_preview1", "proc_exit",
                FunctionType.of(new ValType[] { ValType.I32 }, new ValType[] {}),
                (inst, args) -> { throw new RuntimeException("WASM proc_exit(" + args[0] + ")"); }
            ),
        };
    }

    private Value packSettings(String oracleHash) {
        Objects.requireNonNull(oracleHash, "oracleHash");

        Map<String, Value> settings = new HashMap<>();

        settings.put("ipa_accumulation", ValueFactory.newBoolean(false));

        settings.put("oracle_hash_type", ValueFactory.newString(oracleHash));

        settings.put("disable_zk", ValueFactory.newBoolean(false));

        settings.put("optimized_solidity_verifier", ValueFactory.newBoolean(false));

        return ValueFactory.newMap(toValueMap(settings));
    }

    private byte[] packCommand(String commandName, Map<String, Value> fields) throws IOException {
        try (MessageBufferPacker packer = MessagePack.newDefaultBufferPacker()) {
            packer.packArrayHeader(1);

            packer.packArrayHeader(2);

            packer.packString(commandName);

            packer.packMapHeader(fields.size());

            for (Map.Entry<String, Value> entry : fields.entrySet()) {
                packer.packString(entry.getKey());

                packer.packValue(entry.getValue());
            }

            return packer.toByteArray();
        }
    }

    private void checkResponse(byte[] resp, String expectedVariant) throws IOException {
        try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(resp)) {
            unpacker.unpackArrayHeader();

            String variant = unpacker.unpackString();

            if ("ErrorResponse".equals(variant)) {
                Value errorVal = unpacker.unpackValue();

                throw new IOException("bb error: " + errorVal.toJson());
            }

            if (!expectedVariant.equals(variant)) {
                throw new IOException("Expected " + expectedVariant + " but got " + variant);
            }
        }
    }

    private Map<String, Object> parseResponse(byte[] resp, String expectedVariant) throws IOException {
        try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(resp)) {
            unpacker.unpackArrayHeader();

            String variant = unpacker.unpackString();

            if ("ErrorResponse".equals(variant)) {
                Value errorVal = unpacker.unpackValue();

                throw new IOException("bb error: " + errorVal.toJson());
            }

            if (!expectedVariant.equals(variant)) {
                throw new IOException("Expected " + expectedVariant + " but got " + variant);
            }

            return valueToMap(unpacker.unpackValue());
        }
    }

    private static Map<String, Object> valueToMap(Value v) {
        Map<String, Object> result = new HashMap<>();

        if (v.isMapValue()) {
            for (Map.Entry<Value, Value> entry : v.asMapValue().entrySet()) {
                String key = entry.getKey().asStringValue().asString();

                Value val = entry.getValue();

                if (val.isBinaryValue()) {
                    result.put(key, val.asBinaryValue().asByteArray());
                } else if (val.isBooleanValue()) {
                    result.put(key, val.asBooleanValue().getBoolean());
                } else if (val.isIntegerValue()) {
                    result.put(key, val.asIntegerValue().toLong());
                } else if (val.isStringValue()) {
                    result.put(key, val.asStringValue().asString());
                } else if (val.isArrayValue()) {
                    List<Value> arr = val.asArrayValue().list();

                    byte[][] byteArrays = new byte[arr.size()][];

                    for (int i = 0; i < arr.size(); i++) {
                        byteArrays[i] = arr.get(i).isBinaryValue()
                            ? arr.get(i).asBinaryValue().asByteArray()
                            : new byte[0];
                    }

                    result.put(key, byteArrays);
                } else if (val.isMapValue()) {
                    result.put(key, valueToMap(val));
                }
            }
        }

        return result;
    }

    private static Map<Value, Value> toValueMap(Map<String, Value> map) {
        Map<Value, Value> result = new HashMap<>();

        for (Map.Entry<String, Value> entry : map.entrySet()) {
            result.put(ValueFactory.newString(entry.getKey()), entry.getValue());
        }

        return result;
    }
}
