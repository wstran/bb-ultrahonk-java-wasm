# bb-ultrahonk-java-wasm

A Java SDK for the Barretenberg UltraHonk proving system.

`bb-ultrahonk-java-wasm` runs the official Barretenberg WebAssembly module **directly inside the JVM** via [Chicory](https://github.com/dylibso/chicory) — a pure-Java WebAssembly runtime with an ahead-of-time (AOT) compiler. The SDK requires no JNI, no native binaries, and no external `bb` CLI process. It runs anywhere a Java 21 runtime runs.

## Features

- **Pure Java** — single JAR, no native dependencies, identical behavior across Linux, macOS, and Windows
- **AOT compiled** — Chicory translates the bundled WebAssembly module to JVM bytecode at load time
- **Bundled WASM** — `barretenberg.wasm` ships inside the JAR; no separate download
- **Sandboxed** — WebAssembly executes in an isolated linear memory; the SDK exposes only the host functions Barretenberg requires
- **Stable RPC** — talks to Barretenberg through the standard `bbapi()` MessagePack protocol used by `bb.js`
- **High-level and low-level APIs** — `UltraHonk` for everyday prove/verify, `BarretenbergWasm` for direct access

## Requirements

| | |
|---|---|
| Java | 21 or later |
| Operating system | Linux, macOS, Windows (any architecture supported by your JDK) |
| Memory | 1 GB JVM heap minimum (large circuits may need more) |
| Noir compiler | `nargo` 1.0.0-beta.19 (only required to compile and execute circuits — not needed at runtime) |

The BN254 Common Reference String is loaded automatically. The SDK first checks the local cache at `~/.bb-crs/` (populated by the standard `bb` CLI) and otherwise downloads from `https://crs.aztec.network/`.

## Installation

Add the dependency to your build:

```gradle
dependencies {
    implementation 'bb.ultrahonk:bb-ultrahonk-java-wasm:0.1.0'
}
```

## Quick start

```java
import bb.ultrahonk.*;
import java.nio.file.Path;
import java.util.Map;

try (UltraHonk honk = UltraHonk.create()) {
    // Initialize the BN254 SRS once. Pass a number of points >= the
    // circuit's subgroup size (use the next power of two above your gate count).
    honk.initSrs(1 << 18);

    Map<String, Object> result = honk.prove(
        Path.of("target/my_circuit.json"),
        Path.of("target/my_circuit.gz")
    );

    byte[][] proof         = (byte[][]) result.get("proof");
    byte[][] publicInputs  = (byte[][]) result.get("public_inputs");

    @SuppressWarnings("unchecked")
    Map<String, Object> vk = (Map<String, Object>) result.get("vk");
    byte[] vkBytes         = (byte[]) vk.get("bytes");

    boolean valid = honk.verify(vkBytes, publicInputs, proof);
}
```

## API overview

### `UltraHonk` — high-level prover and verifier

```java
UltraHonk.create();                           // bundled WASM, default CRS cache
UltraHonk.create(Path wasm);                  // custom WASM file
UltraHonk.create(Path wasm, Path crsCache);   // custom WASM file and CRS cache

honk.initSrs(int numPoints);

honk.prove(Path circuitJson, Path witnessGz);
honk.proveKeccak(Path circuitJson, Path witnessGz);
honk.prove(byte[] acir, byte[] witness);

honk.verify(byte[] vk, byte[][] publicInputs, byte[][] proof);
honk.verifyKeccak(byte[] vk, byte[][] publicInputs, byte[][] proof);

honk.computeVk(Path circuitJson);
```

### `BarretenbergWasm` — low-level WASM runtime

```java
BarretenbergWasm wasm = BarretenbergWasm.loadBundled();

wasm.initSrs(g1Points, numPoints, g2Point);
wasm.initSrsFromFiles(g1Path, g2Path, numPoints);

wasm.circuitProve(acirBytes, witnessBytes, "poseidon2");
wasm.circuitVerify(vkBytes, publicInputs, proof, "poseidon2");
wasm.circuitComputeVk(acirBytes, "poseidon2");
```

### `CircuitLoader` — circuit JSON parser

```java
CircuitLoader circuit = CircuitLoader.load(Path.of("my_circuit.json"));

byte[] acir    = circuit.rawBytecode();   // decompressed ACIR
String version = circuit.noirVersion();

for (CircuitLoader.CircuitParam p : circuit.parameters()) {
    System.out.println(p.name() + " " + p.visibility() + " " + p.kind());
}
```

### `CrsLoader` — Common Reference String loader

```java
CrsLoader crs = new CrsLoader();          // default cache: ~/.bb-crs/
byte[] g1     = crs.loadG1(numPoints);
byte[] g2     = crs.loadG2();
```

## Oracle hash modes

UltraHonk supports two oracle hash families. Choose one that matches the verifier you intend to use:

| Mode | Method calls | Use case |
|---|---|---|
| `poseidon2` | `prove`, `verify`, `circuitProve(..., "poseidon2")` | Recursive verification inside another Noir circuit (default) |
| `keccak` | `proveKeccak`, `verifyKeccak`, `circuitProve(..., "keccak")` | On-chain verification via a Solidity verifier contract |

## Performance

Measured on a single CPU thread, executing the Barretenberg WebAssembly module compiled to JVM bytecode by Chicory. The `bb-ultrahonk-java-wasm` benchmark test (`UltraHonkBenchmarkTest`) uses a minimal arithmetic circuit (`x * x == y`) and a 1,024-point SRS:

| Phase | Time |
|---|---|
| WASM load + AOT compile (one-time) | ≈ 8 s |
| SRS initialization | ≈ 17 ms |
| Prove                | ≈ 2.3 s |
| Verify               | ≈ 150 ms |

Larger circuits scale primarily with the proving phase. Verification cost stays roughly constant. The AOT compile cost is paid once per JVM process; subsequent prove/verify calls reuse the compiled module.

To run the benchmark yourself:

```bash
./gradlew test --tests "*.UltraHonkBenchmarkTest"
```

## Build

```bash
./gradlew build       # compile, run tests, produce JARs
./gradlew test        # run unit and benchmark tests
./gradlew javadoc     # generate API documentation
```

Build artifacts are written to `build/libs/`.

## Proving system

| Component | Value |
|---|---|
| Protocol         | UltraHonk |
| Polynomial commitment scheme | KZG |
| Curve            | BN254 |
| Oracle hash      | Poseidon2 (default), Keccak (EVM target) |
| Circuit format   | ACIR |
| WASM runtime     | Chicory 1.7.5 (ahead-of-time compiler) |
| Barretenberg     | 4.2.0-aztecnr-rc.2 |

## Security model

`bb-ultrahonk-java-wasm` runs the Barretenberg WebAssembly module inside Chicory's WebAssembly sandbox:

- The module has no access to the filesystem, network, environment variables, or arbitrary host APIs.
- The host functions exposed to the module are limited to: `random_get` (cryptographically secure via `java.security.SecureRandom`), `clock_time_get`, `proc_exit`, and Barretenberg's internal logging and abort hooks.
- WebAssembly linear memory is bounded; allocations are released by the SDK after each RPC call.
- All public methods validate their arguments and reject `null` and out-of-range values.

The SDK does not introduce a JNI surface, so memory-safety bugs in native code cannot affect the host JVM.

## Project layout

```
bb-ultrahonk-java-wasm/
├── src/main/java/bb/ultrahonk/
│   ├── BarretenbergWasm.java   WASM runtime + bbapi RPC
│   ├── UltraHonk.java          High-level prove / verify API
│   ├── CircuitLoader.java      Compiled circuit JSON parser
│   └── CrsLoader.java          BN254 SRS loader
├── src/main/resources/
│   └── barretenberg.wasm       Bundled Barretenberg module
├── src/test/java/bb/ultrahonk/
│   ├── BarretenbergWasmTest.java
│   ├── CircuitLoaderTest.java
│   └── UltraHonkBenchmarkTest.java
└── src/test/resources/
    ├── test_circuit.json       Minimal test circuit (x * x == y)
    └── test_circuit.gz         Witness for test_circuit
```

## Acknowledgements

This SDK is a thin Java wrapper around the Barretenberg cryptography library developed by [Aztec Labs](https://github.com/AztecProtocol/aztec-packages) and the WebAssembly host provided by [Chicory](https://github.com/dylibso/chicory). See the [`NOTICE`](NOTICE) file for full attribution.

## License

Licensed under the MIT License. See [`LICENSE`](LICENSE) for the full text.

This software bundles the `barretenberg.wasm` binary built from the Aztec Barretenberg cryptography library, which is licensed under the Apache License 2.0. See [`NOTICE`](NOTICE) for required attribution and license information for all bundled and dependent third-party components.
