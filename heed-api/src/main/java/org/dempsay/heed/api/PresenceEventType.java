package org.dempsay.heed.api;

/**
 * Kind of machine-presence transition reported by the agent.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public enum PresenceEventType {
    /** Machine is active with user input. */
    ACTIVE,
    /** Machine is active but idle beyond the configured threshold. */
    IDLE,
    /** Machine was locked. */
    LOCKED,
    /** Machine woke from sleep. */
    WOKE
}
