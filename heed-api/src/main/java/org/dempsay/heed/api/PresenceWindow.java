package org.dempsay.heed.api;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * A presence window derived from observed presence events (FR-3).
 *
 * <p>The bounds come from agent-reported event timestamps, not wall
 * clock. Agent and Studio clocks are independent, so derivation applies
 * a clock-skew guard (PRD 5.3): an event timestamp later than
 * {@code studioNow + maxClockSkew} means the agent clock has run ahead,
 * and the window is rejected rather than silently accepted or clamped.
 * Events in the past are trusted as reported; only future deviation
 * beyond the tolerance is skew.
 *
 * @param start earliest observed event timestamp in the window
 * @param end latest observed event timestamp in the window
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record PresenceWindow(Instant start, Instant end) {

    public PresenceWindow {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(end, "end");
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("end must not be before start");
        }
    }

    /**
     * Derives the window spanned by the given events, guarded against
     * agent/Studio clock skew.
     *
     * @param events observed presence events; must not be empty
     * @param studioNow current instant on the Studio clock
     * @param maxClockSkew tolerated deviation between the agent and
     *         Studio clocks
     * @return the derived presence window
     * @throws IllegalArgumentException if {@code events} is empty, or any
     *         event timestamp is later than {@code studioNow + maxClockSkew}
     * @since 1.0.0
     */
    public static PresenceWindow derive(final List<PresenceEvent> events,
            final Instant studioNow, final Duration maxClockSkew) {
        Objects.requireNonNull(events, "events");
        Objects.requireNonNull(studioNow, "studioNow");
        Objects.requireNonNull(maxClockSkew, "maxClockSkew");
        if (events.isEmpty()) {
            throw new IllegalArgumentException("events must not be empty");
        }
        final Instant start = events.stream()
                .map(PresenceEvent::timestamp)
                .min(Instant::compareTo)
                .orElseThrow();
        final Instant latest = events.stream()
                .map(PresenceEvent::timestamp)
                .max(Instant::compareTo)
                .orElseThrow();
        if (latest.isAfter(studioNow.plus(maxClockSkew))) {
            throw new IllegalArgumentException(
                    "agent clock skew: event timestamp after studioNow + maxClockSkew");
        }
        return new PresenceWindow(start, latest);
    }
}
