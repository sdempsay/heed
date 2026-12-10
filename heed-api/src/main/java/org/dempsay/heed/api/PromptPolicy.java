package org.dempsay.heed.api;

/**
 * Prompt policy returned by the scheduler for {@code GET /state}
 * (PRD 5.3).
 *
 * <p>The agent prompts only when the policy says {@link #ASK} and the
 * machine is active; {@link #AWAY_RECOVERY} replaces the normal
 * check-in with a recovery question covering the away window (FR-2).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public enum PromptPolicy {
    /** A check-in prompt is due. */
    ASK("ask"),
    /** No prompt: away, not active, outside working hours, or cadence not met. */
    QUIET("quiet"),
    /** The machine returned from away; ask the recovery question (FR-2). */
    AWAY_RECOVERY("away-recovery");

    private final String wire;

    PromptPolicy(final String wire) {
        this.wire = wire;
    }

    /**
     * Returns the value used for this policy on the wire.
     *
     * @return the lowercase, hyphenated wire value
     * @since 1.0.0
     */
    public String wire() {
        return wire;
    }
}
