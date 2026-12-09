package org.dempsay.heed;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The API keys this service instance accepts: one shared key plus
 * per-agent keys, so an individual device key can be revoked without
 * disturbing the others (PRD 5.3).
 *
 * <p>The shared key is always accepted, so revoking an agent key does
 * not lock out a device that also holds the shared key. An agent that
 * must be individually revocable should therefore be issued only a
 * per-agent key, never the shared one.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class ApiKeys {

    /** HTTP request header that carries the API key. */
    public static final String HEADER = "X-Heed-Api-Key";

    private final String sharedKey;
    private final Map<String, String> agentKeys = new ConcurrentHashMap<>();

    /**
     * Creates a registry accepting the given shared key.
     *
     * @param sharedKey the shared API key
     * @since 1.0.0
     */
    public ApiKeys(final String sharedKey) {
        Objects.requireNonNull(sharedKey, "sharedKey");
        this.sharedKey = sharedKey;
    }

    /**
     * Returns whether the presented key is the shared key or a current
     * agent key, compared in constant time so response timing does not
     * reveal how much of a wrong key was correct.
     *
     * <p>The shared key is always accepted; see the class note on
     * issuing only per-agent keys to agents that must be revocable.
     *
     * @param presentedKey key from the request header, possibly null
     * @return true if the key is accepted
     * @since 1.0.0
     */
    public boolean isValid(final String presentedKey) {
        if (Objects.isNull(presentedKey)) {
            return false;
        }
        final byte[] presented = presentedKey.getBytes(StandardCharsets.UTF_8);
        if (MessageDigest.isEqual(sharedKey.getBytes(StandardCharsets.UTF_8), presented)) {
            return true;
        }
        for (final String agentKey : agentKeys.values()) {
            if (MessageDigest.isEqual(agentKey.getBytes(StandardCharsets.UTF_8), presented)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Issues, or replaces, the key for one agent.
     *
     * @param agentId identifier of the agent device
     * @param agentKey key issued to the agent
     * @since 1.0.0
     */
    public void issueAgentKey(final String agentId, final String agentKey) {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(agentKey, "agentKey");
        agentKeys.put(agentId, agentKey);
    }

    /**
     * Revokes one agent's key; other agents and the shared key are
     * unaffected.
     *
     * @param agentId identifier of the agent device
     * @return true if an agent key was removed
     * @since 1.0.0
     */
    public boolean revokeAgentKey(final String agentId) {
        Objects.requireNonNull(agentId, "agentId");
        return Objects.nonNull(agentKeys.remove(agentId));
    }
}
