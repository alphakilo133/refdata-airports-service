package net.simforge.refdata.airports.service.chartfox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ChartsConfigTest {
    @TempDir
    File folder;

    @Test
    void tokenIsTakenFromTheFileOfTheLogin() throws IOException {
        assertEquals("abc", ChartsConfig.accessTokenOf(file("{\"token_type\":\"Bearer\",\"access_token\":\"abc\",\"refresh_token\":\"def\"}")));
    }

    @Test
    void brokenFileGivesNoToken() throws IOException {
        assertNull(ChartsConfig.accessTokenOf(file("{")));
        assertNull(ChartsConfig.accessTokenOf(file("{}")));
    }

    private File file(final String content) throws IOException {
        final File file = new File(folder, "chartfox-token.json");
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }
}
