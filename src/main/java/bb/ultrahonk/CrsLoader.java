package bb.ultrahonk;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Loads the BN254 Common Reference String (CRS) for SRS initialization.
 *
 * <p>Resolution order:
 * <ol>
 *   <li>Local cache at {@code ~/.bb-crs/} (written by the bb CLI)</li>
 *   <li>Download from {@code https://crs.aztec.network/}</li>
 * </ol>
 */
public final class CrsLoader {

    private static final String CRS_CDN = "https://crs.aztec.network/";

    private static final Path DEFAULT_CACHE = Path.of(
        System.getProperty("user.home"), ".bb-crs");

    private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();

    private final Path cacheDir;

    /** Create a loader with the default cache directory ({@code ~/.bb-crs/}). */
    public CrsLoader() {
        this(DEFAULT_CACHE);
    }

    /**
     * Create a loader with a custom cache directory.
     *
     * @param cacheDir directory to look for / store CRS data
     */
    public CrsLoader(Path cacheDir) {
        this.cacheDir = Objects.requireNonNull(cacheDir, "cacheDir");
    }

    /**
     * Load G1 points data.
     *
     * @param numPoints number of G1 points to load (must be positive)
     * @return raw G1 data (numPoints * 64 bytes)
     * @throws IOException if data cannot be loaded
     */
    public byte[] loadG1(int numPoints) throws IOException {
        if (numPoints <= 0) {
            throw new IllegalArgumentException("numPoints must be positive: " + numPoints);
        }

        int byteLen = numPoints * 64;

        Path localG1 = cacheDir.resolve("bn254_g1.dat");

        if (Files.exists(localG1) && Files.size(localG1) >= byteLen) {
            try (InputStream is = Files.newInputStream(localG1)) {
                return is.readNBytes(byteLen);
            }
        }

        return downloadRange(CRS_CDN + "g1.dat", 0, byteLen - 1);
    }

    /**
     * Load G2 point data (128 bytes).
     *
     * @return raw G2 data
     * @throws IOException if data cannot be loaded
     */
    public byte[] loadG2() throws IOException {
        Path localG2 = cacheDir.resolve("bn254_g2.dat");

        if (Files.exists(localG2)) {
            return Files.readAllBytes(localG2);
        }

        return download(CRS_CDN + "g2.dat");
    }

    /**
     * Initialize SRS on the given WASM runtime.
     *
     * @param wasm the Barretenberg WASM runtime
     * @param numPoints number of G1 points (must be positive)
     * @throws IOException if CRS cannot be loaded
     */
    public void initSrs(BarretenbergWasm wasm, int numPoints) throws IOException {
        byte[] g1 = loadG1(numPoints);

        byte[] g2 = loadG2();

        wasm.initSrs(g1, numPoints, g2);
    }

    private static byte[] downloadRange(String url, int start, int end) throws IOException {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Range", "bytes=" + start + "-" + end)
                .build();

            HttpResponse<byte[]> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());

            if (response.statusCode() != 200 && response.statusCode() != 206) {
                throw new IOException("CRS download failed: HTTP " + response.statusCode());
            }

            return response.body();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();

            throw new IOException("CRS download interrupted", e);
        }
    }

    private static byte[] download(String url) throws IOException {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .build();

            HttpResponse<byte[]> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());

            if (response.statusCode() != 200) {
                throw new IOException("CRS download failed: HTTP " + response.statusCode());
            }

            return response.body();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();

            throw new IOException("CRS download interrupted", e);
        }
    }
}
