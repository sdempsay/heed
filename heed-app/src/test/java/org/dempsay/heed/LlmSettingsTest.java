package org.dempsay.heed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

/**
 * Tests for {@link LlmSettings} API-key loading from a secret file or
 * the environment.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class LlmSettingsTest {

    /**
     * An explicit key file is read and trimmed.
     *
     * @since 1.0.0
     */
    @Test
    public void readsConfiguredKeyFile() throws Exception {
        final Path keyFile = Files.createTempFile("heed-llm-key", "");
        try {
            Files.writeString(keyFile, "  file-key  \n");
            assertEquals("file-key", LlmSettings.apiKey(keyFile.toString(),
                    Path.of("/no/such/default"), "env-key"));
        } finally {
            Files.deleteIfExists(keyFile);
        }
    }

    /**
     * The default secret path is used when present and no file is
     * configured.
     *
     * @since 1.0.0
     */
    @Test
    public void readsDefaultSecretWhenPresent() throws Exception {
        final Path keyFile = Files.createTempFile("heed-llm-default", "");
        try {
            Files.writeString(keyFile, "secret-key");
            assertEquals("secret-key",
                    LlmSettings.apiKey(null, keyFile, "env-key"));
        } finally {
            Files.deleteIfExists(keyFile);
        }
    }

    /**
     * The environment key is used when no file is configured or present.
     *
     * @since 1.0.0
     */
    @Test
    public void readsEnvironmentKeyWhenNoFile() throws Exception {
        assertEquals("env-key", LlmSettings.apiKey("  ",
                Path.of("/no/such/default"), " env-key "));
    }

    /**
     * A missing key is allowed and returns blank.
     *
     * @since 1.0.0
     */
    @Test
    public void blankWhenUnconfigured() throws Exception {
        assertEquals("", LlmSettings.apiKey(null,
                Path.of("/no/such/default"), null));
    }

    /**
     * An empty configured key file fails closed.
     *
     * @since 1.0.0
     */
    @Test
    public void rejectsEmptyConfiguredKeyFile() throws Exception {
        final Path keyFile = Files.createTempFile("heed-llm-empty", "");
        try {
            Files.writeString(keyFile, "  \n");
            assertThrows(IllegalArgumentException.class,
                    () -> LlmSettings.apiKey(keyFile.toString(),
                            Path.of("/no/such/default"), "env-key"));
        } finally {
            Files.deleteIfExists(keyFile);
        }
    }
}
