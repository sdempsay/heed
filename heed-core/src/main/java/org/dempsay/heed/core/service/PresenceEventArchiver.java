package org.dempsay.heed.core.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import org.dempsay.heed.api.PresenceEvent;
import org.dempsay.heed.core.port.PresenceEventStore;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Presence-event archiving job (FR-15): retires raw presence events
 * aged past the configured retention window from the live append-only
 * store, so the store stops growing with history once the events have
 * been rolled into check-in entries.
 *
 * <p>Archiving is the one carve-out from append-only (FR-6), and it
 * touches raw presence events only: entries and mapping records live
 * in their own append-only stores and are never edited or retired, so
 * they remain intact and queryable after a pass. The retention window
 * is when archiving applies — an event older than the window has had
 * its chance to be consumed by the entry, summary, and rollup flows
 * before it is retired.
 *
 * <p>A pass is idempotent: retired events are gone, so a second pass
 * retires nothing new and the store never shrinks below the retention
 * window.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class PresenceEventArchiver {

    private final PresenceEventStore events;
    private final Duration retention;
    private final Clock clock;

    /**
     * Creates an archiver over the given store.
     *
     * @param events presence-event store to retire through
     * @param retention how far back the live store keeps raw events;
     *     must not be negative
     * @param clock clock supplying the current instant for the cutoff
     * @since 1.0.0
     */
    public PresenceEventArchiver(final PresenceEventStore events,
            final Duration retention, final Clock clock) {
        this.events = Objects.requireNonNull(events, "events");
        this.retention = Objects.requireNonNull(retention, "retention");
        if (retention.isNegative()) {
            throw new IllegalArgumentException("retention must not be negative");
        }
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Runs one archiving pass.
     *
     * <p>Events strictly older than the retention window are retired
     * from the live store. Per-event retire failures never abort the
     * pass: the failed event stays for the next pass and the rest are
     * still processed.
     *
     * @return success wrapping the number of events retired, or a
     *     failure response when the store read fails
     * @since 1.0.0
     */
    public ExceptionalResponse<Integer> archive() {
        return events.findAll().chain((listener, found) -> {
            final Instant cutoff = clock.instant().minus(retention);
            int retired = 0;
            for (final PresenceEvent event : found) {
                if (event.timestamp().isBefore(cutoff)
                        && events.retire(event.id()).wasNoError()) {
                    retired++;
                }
            }
            return ExceptionalResponse.success(retired);
        });
    }
}