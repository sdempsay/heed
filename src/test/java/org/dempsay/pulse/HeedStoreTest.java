package org.dempsay.pulse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.junit.Test;

import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for the domain models and append-only store ports, exercised
 * through the in-memory adapters (FR-6, FR-10, FR-14).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class HeedStoreTest {

    private static final Instant T0 = Instant.parse("2026-12-07T14:00:00Z");
    private static final ZoneId ZONE = ZoneId.of("America/Chicago");

    @Test
    public void appendsAndFindsPresenceEvents() {
        final PresenceEventStore store = new InMemoryHeedStores.PresenceEvents();

        final PresenceEvent active = new PresenceEvent("ev-1", PresenceEventType.ACTIVE, T0, ZONE);
        final PresenceEvent idle = new PresenceEvent("ev-2", PresenceEventType.IDLE,
                T0.plus(Duration.ofMinutes(15)), ZONE);

        final ExceptionalResponse<PresenceEvent> appended = store.append(active);
        assertTrue(appended.wasNoError());
        assertEquals(active, appended.response());
        assertTrue(store.append(idle).wasNoError());

        final ExceptionalResponse<List<PresenceEvent>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(List.of(active, idle), all.response());
    }

    @Test
    public void entryCarriesMultipleSubTaskSplits() {
        final CheckInEntryStore store = new InMemoryHeedStores.Entries();

        final CheckInEntry entry = new CheckInEntry(
                "en-1",
                T0.plus(Duration.ofMinutes(45)),
                ZONE,
                "split across two tasks",
                T0,
                T0.plus(Duration.ofMinutes(45)),
                List.of(
                        new SubTaskSplit("SP-101", Duration.ofMinutes(30)),
                        new SubTaskSplit("SP-102", Duration.ofMinutes(15))),
                null);

        assertTrue(store.append(entry).wasNoError());

        final List<CheckInEntry> found = store.findById("en-1").response();
        assertEquals(1, found.size());
        assertEquals(2, found.getFirst().splits().size());
        assertEquals("SP-102", found.getFirst().splits().get(1).subTaskId());
        assertEquals(Duration.ofMinutes(30), found.getFirst().splits().getFirst().minutes());
    }

    @Test
    public void correctionAppendsNewEntryReferencingOriginal() {
        final CheckInEntryStore store = new InMemoryHeedStores.Entries();

        final CheckInEntry original = new CheckInEntry(
                "en-1", T0.plus(Duration.ofMinutes(45)), ZONE, "notes",
                T0, T0.plus(Duration.ofMinutes(45)), List.of(), null);
        final CheckInEntry correction = new CheckInEntry(
                "en-2", T0.plus(Duration.ofMinutes(45)), ZONE, "corrected notes",
                T0, T0.plus(Duration.ofMinutes(45)), List.of(), "en-1");

        assertTrue(store.append(original).wasNoError());
        assertTrue(store.append(correction).wasNoError());

        final List<CheckInEntry> all = store.findAll().response();
        assertEquals(2, all.size());
        // The original is untouched; the correction references it (FR-6).
        assertNull(all.getFirst().correctsId());
        assertEquals("en-1", all.getLast().correctsId());
    }

    @Test
    public void mappingRecordsSnapshotSubTaskIdAndTitle() {
        final MappingRecordStore store = new InMemoryHeedStores.Mappings();

        final MappingRecord record = new MappingRecord(
                "mp-1", "en-1", "SP-101", "Snapshot title", T0.plus(Duration.ofMinutes(50)));

        assertTrue(store.append(record).wasNoError());

        final List<MappingRecord> forEntry = store.findByEntryId("en-1").response();
        assertEquals(1, forEntry.size());
        assertEquals("SP-101", forEntry.getFirst().subTaskId());
        assertEquals("Snapshot title", forEntry.getFirst().subTaskTitle());
        assertEquals(0, store.findByEntryId("en-2").response().size());
    }

    @Test
    public void splitsRejectNegativeMinutes() {
        assertThrows(IllegalArgumentException.class,
                () -> new SubTaskSplit("SP-101", Duration.ofMinutes(-1)));
    }
}
