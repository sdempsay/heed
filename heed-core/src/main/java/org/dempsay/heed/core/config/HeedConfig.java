package org.dempsay.heed.core.config;

import java.net.InetAddress;
import java.time.Duration;
import java.nio.file.Path;
import java.util.Objects;

import org.dempsay.heed.api.WorkingHours;

/** Studio service configuration. */
@SuppressWarnings("ParameterNumber")
public record HeedConfig(
        InetAddress bindAddress,
        int port,
        Path dataDirectory,
        WorkingHours workingHours,
        String ollamaUrl,
        String ollamaModel,
        String apiKey,
        Duration idleThreshold,
        Duration maxClockSkew,
        Duration inputLull) {

    public static final String DEFAULT_OLLAMA_URL = "http://10.6.66.221:11434";
    public static final String DEFAULT_OLLAMA_MODEL = "qwen4";
    public static final Duration DEFAULT_IDLE_THRESHOLD = Duration.ofMinutes(15);
    public static final Duration DEFAULT_MAX_CLOCK_SKEW = Duration.ofMinutes(5);
    public static final Duration DEFAULT_INPUT_LULL = Duration.ofSeconds(5);

    public HeedConfig(final InetAddress bindAddress, final int port,
            final WorkingHours workingHours, final String ollamaUrl,
            final String apiKey, final Duration idleThreshold,
            final Duration... timing) {
        this(bindAddress, port, Path.of("/tmp/heed-data"), workingHours,
                ollamaUrl, DEFAULT_OLLAMA_MODEL, apiKey, idleThreshold,
                timing.length > 0 ? timing[0] : DEFAULT_MAX_CLOCK_SKEW,
                timing.length > 1 ? timing[1] : DEFAULT_INPUT_LULL);
    }

    public HeedConfig {
        Objects.requireNonNull(bindAddress, "bindAddress");
        if (bindAddress.isAnyLocalAddress()) {
            throw new IllegalArgumentException("bindAddress must name a specific interface, not a wildcard");
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be between 0 and 65535");
        }
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        Objects.requireNonNull(workingHours, "workingHours");
        Objects.requireNonNull(ollamaUrl, "ollamaUrl");
        Objects.requireNonNull(ollamaModel, "ollamaModel");
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("apiKey must not be blank");
        }
        Objects.requireNonNull(idleThreshold, "idleThreshold");
        Objects.requireNonNull(maxClockSkew, "maxClockSkew");
        if (maxClockSkew.isNegative()) {
            throw new IllegalArgumentException("maxClockSkew must not be negative");
        }
        Objects.requireNonNull(inputLull, "inputLull");
        if (inputLull.isNegative()) {
            throw new IllegalArgumentException("inputLull must not be negative");
        }
    }
}
