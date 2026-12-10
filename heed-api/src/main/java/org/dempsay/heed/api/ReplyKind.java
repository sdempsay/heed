package org.dempsay.heed.api;

/**
 * One-tap reply the agent can send in place of a free-text check-in
 * (FR-2).
 *
 * <p>A {@link #SNOOZE_15} reply suppresses all prompts for 15 minutes; an
 * {@link #IN_A_MEETING} reply holds scheduled check-in prompts until the
 * next check-in entry is posted.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public enum ReplyKind {
    /** Snooze all prompts for 15 minutes. */
    SNOOZE_15("snooze-15"),
    /** The user is in a meeting; hold scheduled prompts. */
    IN_A_MEETING("in-a-meeting");

    private final String wire;

    ReplyKind(final String wire) {
        this.wire = wire;
    }

    /**
     * Returns the value used for this kind on the wire.
     *
     * @return the lowercase, hyphenated wire value
     * @since 1.0.0
     */
    public String wire() {
        return wire;
    }

    /**
     * Returns the kind with the given wire value.
     *
     * @param value lowercase, hyphenated wire value
     * @return the matching kind
     * @throws IllegalArgumentException when the value is not a known kind
     * @since 1.0.0
     */
    public static ReplyKind fromWire(final String value) {
        for (final ReplyKind kind : values()) {
            if (kind.wire.equals(value)) {
                return kind;
            }
        }
        throw new IllegalArgumentException("unknown reply kind: " + value);
    }
}
