package org.dempsay.heed;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Resolves the optional LLM API key from a Docker secret file or the
 * environment, matching how {@code heed_api_key} is loaded for the
 * service itself. The key is optional: Ollama native chat needs none,
 * and an OpenAI-compatible router may or may not require Bearer auth.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
final class LlmSettings {

    /** Default Docker secret path for the LLM API key. */
    static final String DEFAULT_KEY_FILE = "/run/secrets/heed_llm_api_key";

    private LlmSettings() {
    }

    /**
     * Reads the LLM API key. An explicitly configured file is required
     * to exist and be non-blank; the default secret path is used only
     * when that file is present; otherwise the environment value is
     * used. A missing key is allowed and returns a blank string.
     *
     * @param configuredFile value of {@code HEED_LLM_API_KEY_FILE}, or
     *     {@code null} when unset
     * @param defaultFile default secret path to probe when no file is
     *     configured
     * @param environmentKey value of {@code HEED_LLM_API_KEY}, or
     *     {@code null} when unset
     * @return the trimmed key, or a blank string when none is configured
     * @throws IOException when a configured or present key file cannot
     *     be read
     * @throws IllegalArgumentException when a configured or present key
     *     file is empty
     * @since 1.0.0
     */
    static String apiKey(final String configuredFile, final Path defaultFile,
            final String environmentKey) throws IOException {
        Objects.requireNonNull(defaultFile, "defaultFile");
        if (Objects.nonNull(configuredFile) && !configuredFile.isBlank()) {
            return readRequiredKey(Path.of(configuredFile), "HEED_LLM_API_KEY_FILE");
        }
        if (Files.isRegularFile(defaultFile)) {
            return readRequiredKey(defaultFile, defaultFile.toString());
        }
        if (Objects.isNull(environmentKey) || environmentKey.isBlank()) {
            return "";
        }
        return environmentKey.trim();
    }

    private static String readRequiredKey(final Path keyFile, final String label)
            throws IOException {
        final String key = Files.readString(keyFile).trim();
        if (key.isBlank()) {
            throw new IllegalArgumentException(label + " is empty");
        }
        return key;
    }
}
