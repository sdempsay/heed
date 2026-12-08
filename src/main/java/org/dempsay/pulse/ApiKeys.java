package org.dempsay.pulse;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The API keys this service instance accepts: one shared key plus
 * per-agent keys, so an individual device key can be revoked without
 * disturbing the others (PRD 5.3).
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
     * agent key.
     *
     * @param presentedKey key from the request header, possibly null
     * @return true if the key is accepted
     * @since 1.0.0
     */
    public boolean isValid(final String presentedKey) {
        if (Objects.isNull(presentedKey)) {
            return false;
        }
        return sharedKey.equals(presentedKey) || agentKeys.containsValue(presentedKey);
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
