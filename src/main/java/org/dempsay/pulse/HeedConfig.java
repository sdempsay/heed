package org.dempsay.pulse;

import java.net.InetAddress;
import java.time.Duration;
import java.util.Objects;

/**
 * Studio service configuration.
 *
 * <p>The bind address must name a specific interface; wildcard addresses
 * such as {@code 0.0.0.0} are rejected so the listener is never exposed
 * on every interface.
 *
 * @param bindAddress LAN interface to bind
 * @param port TCP port; 0 selects an ephemeral port
 * @param workingHours working-hours window for scheduler decisions
 * @param ollamaUrl Ollama base URL used for prompt phrasing
 * @param apiKey shared API key required on every endpoint
 * @param idleThreshold machine-idle threshold beyond which prompts are suppressed
 * @param maxClockSkew tolerated deviation between agent and Studio clocks when
 *     deriving presence windows; must not be negative
 * @param inputLull quiet time without typing after which a due prompt is
 *     released; must not be negative
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record HeedConfig(
        InetAddress bindAddress,
        int port,
        WorkingHours workingHours,
        String ollamaUrl,
        String apiKey,
        Duration idleThreshold,
        Duration maxClockSkew,
        Duration inputLull) {

    /** Default Ollama base URL (PRD 5.2). */
    public static final String DEFAULT_OLLAMA_URL = "http://10.6.66.221:11434";

    /** Default machine-idle threshold (FR-1). */
    public static final Duration DEFAULT_IDLE_THRESHOLD = Duration.ofMinutes(15);

    /** Default tolerated agent/Studio clock deviation (PRD 5.3). */
    public static final Duration DEFAULT_MAX_CLOCK_SKEW = Duration.ofMinutes(5);

    /** Default input lull before a due prompt is released (FR-2). */
    public static final Duration DEFAULT_INPUT_LULL = Duration.ofSeconds(5);

    public HeedConfig {
        Objects.requireNonNull(bindAddress, "bindAddress");
        if (bindAddress.isAnyLocalAddress()) {
            throw new IllegalArgumentException(
                    "bindAddress must name a specific interface, not a wildcard");
        }
        Objects.requireNonNull(workingHours, "workingHours");
        Objects.requireNonNull(ollamaUrl, "ollamaUrl");
        Objects.requireNonNull(apiKey, "apiKey");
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
