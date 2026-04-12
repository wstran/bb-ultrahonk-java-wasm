package bb.ultrahonk;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CircuitLoaderTest {

    private static Path bundledCircuit() throws IOException {
        Path tmp = Files.createTempFile("test_circuit", ".json");

        try (InputStream is = CircuitLoaderTest.class.getResourceAsStream("/test_circuit.json")) {
            assertNotNull(is, "test_circuit.json fixture missing");

            Files.copy(is, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }

        return tmp;
    }

    @Test
    void loadParsesValidCircuit() throws Exception {
        CircuitLoader loader = CircuitLoader.load(bundledCircuit());

        assertNotNull(loader.base64Bytecode());

        assertFalse(loader.base64Bytecode().isEmpty());

        assertNotNull(loader.noirVersion());

        assertFalse(loader.parameters().isEmpty());

        byte[] raw = loader.rawBytecode();

        assertTrue(raw.length > 0);
    }

    @Test
    void rejectsNonexistentFile() {
        assertThrows(Exception.class, () -> CircuitLoader.load(Path.of("/nonexistent.json")));
    }

    @Test
    void parametersAndPublicInputsParsed() throws Exception {
        CircuitLoader loader = CircuitLoader.load(bundledCircuit());

        assertEquals(2, loader.parameters().size());

        assertEquals(1, loader.publicInputs().size());

        assertEquals("y", loader.publicInputs().get(0).name());
    }

    @Test
    void rawBytecodeIsCloned() throws Exception {
        CircuitLoader loader = CircuitLoader.load(bundledCircuit());

        byte[] first = loader.rawBytecode();

        first[0] = 0x42;

        byte[] second = loader.rawBytecode();

        assertNotEquals(0x42, second[0]);
    }
}
