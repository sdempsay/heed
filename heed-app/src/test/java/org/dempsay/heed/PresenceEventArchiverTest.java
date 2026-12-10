package org.dempsay.heed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.Before;
import org.junit.Test;

import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.heed.api.MappingRecord;
import org.dempsay.heed.api.PresenceEvent;
import org.dempsay.heed.api.PresenceEventType;
import org.dempsay.heed.api.SubTaskSplit;
import org.dempsay.heed.core.port.CheckInEntryStore;
import org.dempsay.heed.core.port.MappingRecordStore;
import org.dempsay.heed.core.port.PresenceEventStore;
import org.dempsay.heed.core.service.PresenceEventArchiver;
import org.dempsay.heed.store.HeedStoreFactory;
import org.dempsay.heed.store.HeedStoreGraph;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link PresenceEventArchiver} against the in-memory Aether
 * stores (TODO item 13, FR-15): raw events aged past the retention
 * window are retired from the live store, entries and mappings remain
 * intact and queryable, and store growth stops after archiving.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class PresenceEventArchiverTest {

    private static final Instant T0 = Instant.parse("2026-12-08T12:00:00Z");
    private static final ZoneId ZONE = ZoneId.of("America/New_York");

    /** Retention window under test; the cutoff is T0 minus this. */
    private static final Duration RETENTION = Duration.ofDays(7);

    private PresenceEventStore presenceEvents;
    private CheckInEntryStore entries;
    private MappingRecordStore mappings;

    /**
     * Builds the port adapters over fresh in-memory Aether stores.
     *
     * @since 1.0.0
     */
    @Before
    public void setUp() {
        final HeedStoreGraph stores = HeedStoreFactory.create(false, null);
        presenceEvents = stores.presenceEvents();
        entries = stores.entries();
        mappings = stores.mappings();
    }

    /**
     * Only events strictly older than the retention window are
     * retired; the window's events stay in the live store.
     *
     * @since 1.0.0
     */
    @Test
    public void retiresEventsOlderThanRetentionWindow() {
        assertTrue(presenceEvents.append(event("evt-old-1",
                Instant.parse("2026-11-20T09:00:00Z"))).wasNoError());
        assertTrue(presenceEvents.append(event("evt-old-2",
                Instant.parse("2026-11-28T09:00:00Z"))).wasNoError());
        assertTrue(presenceEvents.append(event("evt-new-1",
                Instant.parse("2026-12-05T09:00:00Z"))).wasNoError());
        assertTrue(presenceEvents.append(event("evt-new-2", T0.minusSeconds(3600)))
                .wasNoError());

        final ExceptionalResponse<Integer> archived = archiver(T0).archive();
        assertTrue(archived.wasNoError());
        assertEquals(2, archived.response().intValue());

        final List<PresenceEvent> remaining = presenceEvents.findAll().response();
        assertEquals(List.of("evt-new-1", "evt-new-2"),
                remaining.stream().map(PresenceEvent::id).toList());
    }

    /**
     * Archiving touches raw events only: entries and mapping records
     * live in their own append-only stores and stay intact and
     * queryable after a pass (FR-6).
     *
     * @since 1.0.0
     */
    @Test
    public void leavesEntriesAndMappingsIntactAndQueryable() {
        assertTrue(presenceEvents.append(event("evt-old",
                Instant.parse("2026-11-20T09:00:00Z"))).wasNoError());
        final CheckInEntry entry = new CheckInEntry("entry-1", T0, ZONE, "morning focus",
                T0.minusSeconds(2700), T0,
                List.of(new SubTaskSplit("st-1", Duration.ofMinutes(45))), null, true);
        assertTrue(entries.append(entry).wasNoError());
        final MappingRecord record = new MappingRecord(
                "map-1", "entry-1", "st-1", "Focus work", T0);
        assertTrue(mappings.append(record).wasNoError());

        assertEquals(1, archiver(T0).archive().response().intValue());

        assertEquals(List.of(entry), entries.findAll().response());
        assertEquals(List.of(record), mappings.findByEntryId("entry-1").response());
    }

    /**
     * The live store stops growing with history after archiving: aged
     * events are retired pass after pass, appends keep working, and
     * the store plateaus within the retention window.
     *
     * @since 1.0.0
     */
    @Test
    public void storeGrowthStopsAfterArchiving() {
        // Pass 1: a spread of events accumulates; two are past the
        // window and get retired.
        assertTrue(presenceEvents.append(event("evt-a",
                Instant.parse("2026-11-25T09:00:00Z"))).wasNoError());
        assertTrue(presenceEvents.append(event("evt-b",
                Instant.parse("2026-11-29T09:00:00Z"))).wasNoError());
        assertTrue(presenceEvents.append(event("evt-c",
                Instant.parse("2026-12-07T09:00:00Z"))).wasNoError());
        assertEquals(3, presenceEvents.findAll().response().size());

        assertEquals(2, archiver(T0).archive().response().intValue());
        assertEquals(1, presenceEvents.findAll().response().size());

        // Pass 2, three days later: nothing has aged past the window,
        // so the store keeps the recent events and takes the new one.
        final Instant later = T0.plus(Duration.ofDays(3));
        assertTrue(presenceEvents.append(event("evt-d", later.minusSeconds(60)))
                .wasNoError());
        assertEquals(0, archiver(later).archive().response().intValue());
        assertEquals(2, presenceEvents.findAll().response().size());

        // Pass 3, ten days after that: everything but the newest event
        // has aged out. The store plateaus within the window — it no
        // longer grows with history.
        final Instant muchLater = later.plus(Duration.ofDays(10));
        assertTrue(presenceEvents.append(event("evt-e", muchLater)).wasNoError());
        assertEquals(2, archiver(muchLater).archive().response().intValue());
        assertEquals(List.of("evt-e"), presenceEvents.findAll().response().stream()
                .map(PresenceEvent::id).toList());
    }

    private PresenceEventArchiver archiver(final Instant now) {
        return new PresenceEventArchiver(presenceEvents, RETENTION,
                Clock.fixed(now, ZoneOffset.UTC));
    }

    private static PresenceEvent event(final String id, final Instant timestamp) {
        return new PresenceEvent(id, PresenceEventType.ACTIVE, timestamp, ZONE);
    }
}