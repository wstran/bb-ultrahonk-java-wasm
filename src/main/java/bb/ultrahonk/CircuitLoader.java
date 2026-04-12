package bb.ultrahonk;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Loads compiled Noir circuit JSON and extracts raw ACIR bytecode.
 *
 * <p>Circuit JSON is produced by {@code nargo compile}. The bytecode field
 * is base64-encoded, gzip-compressed ACIR. This class handles decompression
 * to produce raw bytes suitable for {@link BarretenbergWasm}.
 */
public final class CircuitLoader {

    private static final Gson GSON = new Gson();

    private final JsonObject circuitJson;

    private final Path sourcePath;

    private byte[] rawBytecode;

    private CircuitLoader(JsonObject circuitJson, Path sourcePath) {
        this.circuitJson = circuitJson;
        this.sourcePath = sourcePath;
    }

    /**
     * Load a compiled circuit JSON file.
     *
     * @param jsonPath path to the {@code .json} file from {@code nargo compile}
     * @return parsed circuit
     * @throws IOException if the file cannot be read
     * @throws IllegalArgumentException if JSON structure is invalid
     */
    public static CircuitLoader load(Path jsonPath) throws IOException {
        String content = Files.readString(jsonPath);

        JsonObject json = GSON.fromJson(content, JsonObject.class);

        if (json == null || !json.has("bytecode") || !json.has("abi")) {
            throw new IllegalArgumentException(
                "Invalid circuit JSON (missing 'bytecode' or 'abi'): " + jsonPath);
        }

        return new CircuitLoader(json, jsonPath);
    }

    /**
     * Returns the raw decompressed ACIR bytecode.
     * The bytecode field in circuit JSON is base64(gzip(acir)).
     *
     * @return raw ACIR bytes ready for WASM consumption
     * @throws IOException if decompression fails
     */
    public byte[] rawBytecode() throws IOException {
        if (rawBytecode == null) {
            String b64 = circuitJson.get("bytecode").getAsString();

            byte[] compressed = Base64.getDecoder().decode(b64);

            rawBytecode = decompress(compressed);
        }

        return rawBytecode.clone();
    }

    /**
     * Returns the base64-encoded bytecode string as stored in the JSON.
     *
     * @return base64 bytecode string
     */
    public String base64Bytecode() {
        return circuitJson.get("bytecode").getAsString();
    }

    /**
     * Returns the Noir compiler version.
     *
     * @return compiler version string
     */
    public String noirVersion() {
        JsonElement v = circuitJson.get("noir_version");

        return v != null ? v.getAsString() : "unknown";
    }

    /** Returns the path this circuit was loaded from. */
    public Path sourcePath() {
        return sourcePath;
    }

    /**
     * Returns all circuit parameters from the ABI.
     *
     * @return unmodifiable list of parameters
     */
    public List<CircuitParam> parameters() {
        JsonObject abi = circuitJson.getAsJsonObject("abi");

        JsonArray paramsArr = abi.getAsJsonArray("parameters");

        if (paramsArr == null) {
            return Collections.emptyList();
        }

        List<CircuitParam> params = new ArrayList<>(paramsArr.size());

        for (JsonElement elem : paramsArr) {
            JsonObject param = elem.getAsJsonObject();

            String name = param.get("name").getAsString();

            String visibility = param.get("visibility").getAsString();

            JsonObject type = param.getAsJsonObject("type");

            String kind = type != null ? type.get("kind").getAsString() : "unknown";

            params.add(new CircuitParam(name, visibility, kind, type));
        }

        return Collections.unmodifiableList(params);
    }

    /**
     * Returns only the public input parameters.
     *
     * @return unmodifiable list of public parameters
     */
    public List<CircuitParam> publicInputs() {
        return parameters().stream()
            .filter(p -> "public".equals(p.visibility()))
            .toList();
    }

    private static byte[] decompress(byte[] compressed) throws IOException {
        try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            return gis.readAllBytes();
        }
    }

    /**
     * A circuit parameter with its ABI metadata.
     *
     * @param name parameter name
     * @param visibility "public" or "private"
     * @param kind type kind ("field", "array", "integer", etc.)
     * @param typeJson full type descriptor from the ABI
     */
    public record CircuitParam(String name, String visibility, String kind, JsonObject typeJson) {}
}
