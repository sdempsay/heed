package org.dempsay.heed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.junit.Test;

import org.dempsay.heed.api.PresenceEvent;
import org.dempsay.heed.api.PresenceEventType;
import org.dempsay.heed.api.PresenceWindow;

/**
 * Tests for {@link PresenceWindow} derivation and its clock-skew guard.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class PresenceWindowTest {

    private static final ZoneId ZONE = ZoneId.of("America/Chicago");

    private static PresenceEvent event(final String id, final Instant timestamp) {
        return new PresenceEvent(id, PresenceEventType.ACTIVE, timestamp, ZONE);
    }

    @Test
    public void derivesWindowFromEarliestToLatestEvent() {
        final Instant start = Instant.parse("2026-12-07T14:00:00Z");
        final List<PresenceEvent> events = List.of(
                event("ev-2", start.plus(Duration.ofMinutes(15))),
                event("ev-1", start),
                event("ev-3", start.plus(Duration.ofMinutes(5))));
        final Instant studioNow = start.plus(Duration.ofMinutes(20));

        final PresenceWindow window =
                PresenceWindow.derive(events, studioNow, Duration.ofMinutes(5));

        assertEquals(start, window.start());
        assertEquals(start.plus(Duration.ofMinutes(15)), window.end());
    }

    @Test
    public void rejectsEventBeyondClockSkewTolerance() {
        final Instant studioNow = Instant.parse("2026-12-07T14:00:00Z");
        final List<PresenceEvent> events = List.of(
                event("ev-1", studioNow.minus(Duration.ofMinutes(10))),
                event("ev-2", studioNow.plus(Duration.ofMinutes(10))));

        assertThrows(IllegalArgumentException.class,
                () -> PresenceWindow.derive(events, studioNow, Duration.ofMinutes(5)));
    }

    @Test
    public void trustsEventsWithinClockSkewTolerance() {
        final Instant studioNow = Instant.parse("2026-12-07T14:00:00Z");
        final Instant agentAhead = studioNow.plus(Duration.ofMinutes(2));
        final List<PresenceEvent> events = List.of(event("ev-1", agentAhead));

        final PresenceWindow window =
                PresenceWindow.derive(events, studioNow, Duration.ofMinutes(5));

        assertEquals(agentAhead, window.end());
    }

    @Test
    public void rejectsEmptyEvents() {
        final Instant studioNow = Instant.parse("2026-12-07T14:00:00Z");
        assertThrows(IllegalArgumentException.class,
                () -> PresenceWindow.derive(List.of(), studioNow, Duration.ofMinutes(5)));
    }

    @Test
    public void rejectsEndBeforeStart() {
        final Instant now = Instant.parse("2026-12-07T14:00:00Z");
        assertThrows(IllegalArgumentException.class,
                () -> new PresenceWindow(now, now.minusSeconds(1)));
    }
}
