package org.dempsay.heed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.Before;
import org.junit.Test;

import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.aether.store.memory.InMemoryAetherResourceStore;
import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.heed.api.MappingRecord;
import org.dempsay.heed.api.SubTask;
import org.dempsay.heed.api.SubTaskSplit;
import org.dempsay.heed.api.WeeklyReport;
import org.dempsay.heed.api.WorkingHours;
import org.dempsay.heed.core.port.Redaction;
import org.dempsay.heed.core.service.WeeklyRollup;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link WeeklyRollup}: the planned-vs-recorded mapping,
 * the unplanned-time case, and the review/redact gate on the Markdown
 * artifact (TODO item 12, FR-7).
 *
 * <p>The clock is fixed mid-week — Wednesday 2026-12-09 — so the
 * current week is Monday 2026-12-07 through Sunday 2026-12-13 in
 * {@code America/Chicago}, the working-hours zone.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class WeeklyRollupTest {

    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-12-09T15:00:00Z"), ZoneOffset.UTC);

    private AetherCheckInEntryStore entries;
    private AetherMappingRecordStore mappings;
    private FakeSubTaskCatalog catalog;
    private WeeklyRollup rollup;

    /**
     * Starts a rollup over fresh in-memory stores and a fake catalog.
     *
     * @since 1.0.0
     */
    @Before
    public void setUp() {
        entries = new AetherCheckInEntryStore(
                new InMemoryAetherResourceStore<CheckInEntry>());
        mappings = new AetherMappingRecordStore(
                new InMemoryAetherResourceStore<MappingRecord>());
        catalog = new FakeSubTaskCatalog();
        rollup = new WeeklyRollup(entries, mappings, catalog,
                WorkingHours.defaults(), CLOCK);
    }

    /**
     * Maps the week's entries to the catalog's sub-tasks and lists the
     * planned sub-tasks with recorded time; the title prefers the
     * mapping-record snapshot so history does not drift (FR-7).
     *
     * @since 1.0.0
     */
    @Test
    public void listsPlannedVsRecorded() {
        catalog.seed(new SubTask("SP-1", "Design"));
        catalog.seed(new SubTask("SP-2", "Build"));
        appendEntry("e1", "2026-12-08T16:00:00Z", 60,
                new SubTaskSplit("SP-1", Duration.ofMinutes(60)));
        appendEntry("e2", "2026-12-09T15:00:00Z", 90,
                new SubTaskSplit("SP-1", Duration.ofMinutes(30)),
                new SubTaskSplit("SP-2", Duration.ofMinutes(45)));
        appendMapping("m1", "e2", "SP-2", "Build (retro)");

        final ExceptionalResponse<WeeklyReport> reported = rollup.rollup();
        assertTrue(reported.wasNoError());
        final WeeklyReport report = reported.response();
        assertEquals(LocalDate.of(2026, 12, 7), report.weekStart());
        assertEquals(LocalDate.of(2026, 12, 13), report.weekEnd());
        assertEquals(2, report.subTasks().size());
        assertEquals(new WeeklyReport.SubTaskTime("SP-1", "Design", 90),
                report.subTasks().get(0));
        assertEquals(new WeeklyReport.SubTaskTime("SP-2", "Build (retro)", 45),
                report.subTasks().get(1));
        assertEquals(0, report.unplannedMinutes());
    }

    /**
     * Unplanned time: entries with no splits contribute their whole
     * window, splits naming a sub-task outside the catalog contribute
     * their minutes, and entries outside the week do not count.
     *
     * @since 1.0.0
     */
    @Test
    public void countsUnplannedTime() {
        catalog.seed(new SubTask("SP-1", "Design"));
        appendEntry("e1", "2026-12-08T16:00:00Z", 90);
        appendEntry("e2", "2026-12-09T15:00:00Z", 20,
                new SubTaskSplit("SP-9", Duration.ofMinutes(20)));
        appendEntry("e3", "2026-12-06T16:00:00Z", 120);

        final ExceptionalResponse<WeeklyReport> reported = rollup.rollup();
        assertTrue(reported.wasNoError());
        final WeeklyReport report = reported.response();
        assertEquals(110, report.unplannedMinutes());
        assertEquals(new WeeklyReport.SubTaskTime("SP-1", "Design", 0),
                report.subTasks().get(0));
    }

    /**
     * The Markdown artifact passes the review/redact gate before it
     * leaves the machine; a failing review blocks it (FR-7).
     *
     * @since 1.0.0
     */
    @Test
    public void markdownPassesRedactionGate() {
        catalog.seed(new SubTask("SP-1", "Design"));
        appendEntry("e1", "2026-12-08T16:00:00Z", 60,
                new SubTaskSplit("SP-1", Duration.ofMinutes(60)));
        final Redaction passing = markdown -> ExceptionalResponse.success(markdown);

        final ExceptionalResponse<String> artifact = rollup.markdown(passing);
        assertTrue(artifact.wasNoError());
        assertTrue(artifact.response().contains("SP-1"));
        assertTrue(artifact.response().contains("60 min"));

        final Redaction failing = markdown -> ExceptionalResponse.failure();
        assertTrue(rollup.markdown(failing).wasError());
    }

    /**
     * A catalog read failure travels as a failure response; nothing is
     * rolled up.
     *
     * @since 1.0.0
     */
    @Test
    public void catalogFailureFailsRollup() {
        catalog.fail();
        assertTrue(rollup.rollup().wasError());
    }

    private void appendEntry(final String id, final String timestamp,
            final int windowMinutes, final SubTaskSplit... splits) {
        final Instant at = Instant.parse(timestamp);
        final ExceptionalResponse<CheckInEntry> appended = entries.append(
                new CheckInEntry(id, at, ZoneId.of("America/Chicago"), "",
                        at.minus(Duration.ofMinutes(windowMinutes)), at,
                        List.of(splits), null, true));
        assertTrue(appended.wasNoError());
    }

    private void appendMapping(final String id, final String entryId,
            final String subTaskId, final String subTaskTitle) {
        final ExceptionalResponse<MappingRecord> appended = mappings.append(
                new MappingRecord(id, entryId, subTaskId, subTaskTitle,
                        CLOCK.instant()));
        assertTrue(appended.wasNoError());
    }
}