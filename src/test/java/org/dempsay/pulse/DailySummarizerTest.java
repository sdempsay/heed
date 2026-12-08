package org.dempsay.pulse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;

import org.junit.Before;
import org.junit.Test;

import org.dempsay.aether.api.access.AetherPrincipal;
import org.dempsay.aether.api.store.AetherAck;
import org.dempsay.aether.api.store.AetherPersisted;
import org.dempsay.aether.api.store.AetherResourceMetadata;
import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.aether.api.store.UpdateOptions;
import org.dempsay.aether.store.memory.InMemoryAetherResourceStore;
import org.dempsay.utils.exceptional.api.ExceptionalListener;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link DailySummarizer} against the in-memory Aether
 * stores (TODO item 11, FR-11): the job catches up for missed days,
 * maps the previous day's entries with a snapshotted sub-task id and
 * title, and batches a day's unmatched work into exactly one
 * no-carrier post.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class DailySummarizerTest {

    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

    // Fixed Studio clock: Chicago 2026-12-06 09:00, so every day
    // before 2026-12-06 is owed for summarization.
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-06T15:00:00Z"), ZoneOffset.UTC);

    private AetherCheckInEntryStore entries;
    private AetherMappingRecordStore mappings;
    private AetherDailySummaryStore summaries;
    private AetherUnmatchedPostStore posts;
    private DailySummarizer summarizer;

    /**
     * Creates fresh in-memory stores and a job over them.
     *
     * @since 1.0.0
     */
    @Before
    public void setUp() {
        entries = new AetherCheckInEntryStore(new InMemoryAetherResourceStore<>());
        mappings = new AetherMappingRecordStore(new InMemoryAetherResourceStore<>());
        summaries = new AetherDailySummaryStore(new InMemoryAetherResourceStore<>());
        posts = new AetherUnmatchedPostStore(new InMemoryAetherResourceStore<>());
        summarizer = new DailySummarizer(entries, mappings, summaries, posts,
                WorkingHours.defaults(), CLOCK);
    }

    /**
     * With no watermark the job bootstraps from the oldest entry and
     * watermarks every day up to yesterday, including days with no
     * entries; a second run owes nothing and appends nothing twice.
     *
     * @since 1.0.0
     */
    @Test
    public void catchesUpMissedDaysIncludingEmptyDays() {
        assertTrue(entries.append(entry("e1", "2026-12-03T20:00:00Z",
                List.of(new SubTaskSplit("st-1", Duration.ofMinutes(30))))).wasNoError());
        assertTrue(entries.append(entry("e2", "2026-12-04T19:00:00Z", List.of())).wasNoError());
        assertTrue(mappings.append(new MappingRecord("map-seed", "seed-entry", "st-1",
                "Focus work", Instant.parse("2026-12-01T15:00:00Z"))).wasNoError());

        final ExceptionalResponse<Integer> ran = summarizer.summarize();
        assertTrue(ran.wasNoError());
        assertEquals(Integer.valueOf(3), ran.response());

        final ExceptionalResponse<List<DailySummary>> watermarks = summaries.findAll();
        assertTrue(watermarks.wasNoError());
        // The store lists by record id, so sort by day to compare.
        assertEquals(List.of(LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 4),
                        LocalDate.of(2026, 12, 5)),
                watermarks.response().stream().map(DailySummary::day).sorted().toList());

        // e1 maps to the known sub-task with its snapshotted title;
        // e2 has no splits and lands in the one post for its day.
        final ExceptionalResponse<List<MappingRecord>> mapped = mappings.findAll();
        assertTrue(mapped.wasNoError());
        assertEquals(2, mapped.response().size());
        final MappingRecord e1 = findByEntry(mapped.response(), "e1");
        assertEquals("st-1", e1.subTaskId());
        assertEquals("Focus work", e1.subTaskTitle());

        final ExceptionalResponse<List<UnmatchedPost>> stored = posts.findAll();
        assertTrue(stored.wasNoError());
        assertEquals(1, stored.response().size());
        assertEquals(LocalDate.of(2026, 12, 4), stored.response().get(0).day());
        assertEquals(List.of("e2"), stored.response().get(0).entryIds());

        // The second run owes nothing: the latest watermark is
        // yesterday, and no record is appended twice.
        final ExceptionalResponse<Integer> again = summarizer.summarize();
        assertTrue(again.wasNoError());
        assertEquals(Integer.valueOf(0), again.response());
        assertEquals(2, mappings.findAll().response().size());
        assertEquals(1, posts.findAll().response().size());
        assertEquals(3, summaries.findAll().response().size());
    }

    /**
     * A mapping record snapshots the sub-task id and title at mapping
     * time: a later mapping carrying an updated title never rewrites
     * the earlier records (FR-6, FR-7).
     *
     * @since 1.0.0
     */
    @Test
    public void snapshotsSubTaskIdAndTitleAtMappingTime() {
        assertTrue(mappings.append(new MappingRecord("map-1", "seed-1", "st-1",
                "Focus work", Instant.parse("2026-12-01T15:00:00Z"))).wasNoError());
        assertTrue(entries.append(entry("e1", "2026-12-05T20:00:00Z",
                List.of(new SubTaskSplit("st-1", Duration.ofMinutes(45))))).wasNoError());

        assertTrue(summarizer.summarize().wasNoError());

        // A later mapping carries an updated title for the same
        // sub-task; the snapshotted record must not change.
        assertTrue(mappings.append(new MappingRecord("map-2", "seed-2", "st-1",
                "Deep focus", Instant.parse("2026-12-05T21:00:00Z"))).wasNoError());

        final ExceptionalResponse<List<MappingRecord>> mapped = mappings.findAll();
        assertTrue(mapped.wasNoError());
        assertEquals(3, mapped.response().size());
        final MappingRecord e1 = findByEntry(mapped.response(), "e1");
        assertEquals("st-1", e1.subTaskId());
        assertEquals("Focus work", e1.subTaskTitle());
        assertEquals("Deep focus", findByEntry(mapped.response(), "seed-2").subTaskTitle());

        // All work matched, so the day leaves no post.
        final ExceptionalResponse<List<UnmatchedPost>> stored = posts.findAll();
        assertTrue(stored.wasNoError());
        assertTrue(stored.response().isEmpty());
    }

    /**
     * Unmatched work — entries with no splits, and entries whose splits
     * name a sub-task outside the known catalog — is batched into
     * exactly one no-carrier post per day, while the day's known
     * splits still map.
     *
     * @since 1.0.0
     */
    @Test
    public void batchesUnmatchedWorkIntoOnePostPerDay() {
        assertTrue(mappings.append(new MappingRecord("map-seed", "seed-entry", "st-1",
                "Focus work", Instant.parse("2026-12-01T15:00:00Z"))).wasNoError());
        assertTrue(entries.append(entry("u1", "2026-12-04T18:00:00Z", List.of())).wasNoError());
        assertTrue(entries.append(entry("u2", "2026-12-04T19:00:00Z", List.of())).wasNoError());
        assertTrue(entries.append(entry("u3", "2026-12-04T20:00:00Z", List.of())).wasNoError());
        // Known split plus an unknown one: the known split maps and the
        // entry still lands in the post.
        assertTrue(entries.append(entry("u4", "2026-12-04T21:00:00Z",
                List.of(new SubTaskSplit("st-1", Duration.ofMinutes(20)),
                        new SubTaskSplit("st-9", Duration.ofMinutes(10))))).wasNoError());
        assertTrue(entries.append(entry("u5", "2026-12-05T18:00:00Z", List.of())).wasNoError());

        final ExceptionalResponse<Integer> ran = summarizer.summarize();
        assertTrue(ran.wasNoError());
        assertEquals(Integer.valueOf(2), ran.response());

        final ExceptionalResponse<List<UnmatchedPost>> stored = posts.findAll();
        assertTrue(stored.wasNoError());
        assertEquals(2, stored.response().size());
        // The store lists by record id, so sort by day to compare.
        final List<UnmatchedPost> byDay = stored.response().stream()
                .sorted(Comparator.comparing(UnmatchedPost::day))
                .toList();
        assertEquals(LocalDate.of(2026, 12, 4), byDay.get(0).day());
        assertEquals(List.of("u1", "u2", "u3", "u4"), byDay.get(0).entryIds());
        assertEquals(LocalDate.of(2026, 12, 5), byDay.get(1).day());
        assertEquals(List.of("u5"), byDay.get(1).entryIds());

        // The one known split of u4 still mapped.
        final ExceptionalResponse<List<MappingRecord>> mapped = mappings.findAll();
        assertTrue(mapped.wasNoError());
        assertEquals(2, mapped.response().size());
        final MappingRecord u4 = findByEntry(mapped.response(), "u4");
        assertEquals("st-1", u4.subTaskId());
    }

    /**
     * Today is never summarized: it is owed by the next day's run, so
     * an entry from today leaves no new watermark, mapping, or post.
     *
     * @since 1.0.0
     */
    @Test
    public void leavesTodayUnsummarized() {
        assertTrue(mappings.append(new MappingRecord("map-seed", "seed-entry", "st-1",
                "Focus work", Instant.parse("2026-12-01T15:00:00Z"))).wasNoError());
        assertTrue(entries.append(entry("e1", "2026-12-06T15:00:00Z",
                List.of(new SubTaskSplit("st-1", Duration.ofMinutes(30))))).wasNoError());

        final ExceptionalResponse<Integer> ran = summarizer.summarize();
        assertTrue(ran.wasNoError());
        assertEquals(Integer.valueOf(0), ran.response());
        assertTrue(summaries.findAll().response().isEmpty());
        // Only the seed mapping exists: today's entry was not mapped.
        assertEquals(1, mappings.findAll().response().size());
        assertTrue(posts.findAll().response().isEmpty());
    }

    /**
     * With no entries and no watermark there is nothing to bootstrap
     * from: the run is a no-op.
     *
     * @since 1.0.0
     */
    @Test
    public void noEntriesIsANoOp() {
        final ExceptionalResponse<Integer> ran = summarizer.summarize();
        assertTrue(ran.wasNoError());
        assertEquals(Integer.valueOf(0), ran.response());
        assertTrue(summaries.findAll().response().isEmpty());
    }

    /**
     * A failed day stops the pass: when day N's append fails, day N+1
     * is not summarized ahead of it, and the next run retries from the
     * failed day (Peyton review of d3acfbe, blocking fix #2).
     *
     * @since 1.0.0
     */
    @Test
    public void failedDayStopsThePassAndIsRetried() {
        assertTrue(mappings.append(new MappingRecord("map-seed", "seed-entry", "st-1",
                "Focus work", Instant.parse("2026-12-01T15:00:00Z"))).wasNoError());
        assertTrue(entries.append(entry("e1", "2026-12-04T18:00:00Z",
                List.of(new SubTaskSplit("st-1", Duration.ofMinutes(30))))).wasNoError());
        assertTrue(entries.append(entry("e2", "2026-12-05T18:00:00Z",
                List.of(new SubTaskSplit("st-1", Duration.ofMinutes(45))))).wasNoError());

        // Fail every mapping append for the first run: day 2026-12-04
        // fails, so the pass must stop and 2026-12-05 must not run.
        final AetherMappingRecordStore failing = new AetherMappingRecordStore(
                new AetherResourceStore<MappingRecord>() {
                    @Override
                    public ExceptionalResponse<AetherPersisted<MappingRecord>> create(
                            final ExceptionalListener listener,
                            final AetherPrincipal principal, final MappingRecord resource) {
                        return ExceptionalResponse.failure();
                    }

                    @Override
                    public ExceptionalResponse<AetherPersisted<MappingRecord>> create(
                            final ExceptionalListener listener,
                            final AetherPrincipal principal, final MappingRecord resource,
                            final String id) {
                        return ExceptionalResponse.failure();
                    }

                    @Override
                    public ExceptionalResponse<AetherPersisted<MappingRecord>> read(
                            final ExceptionalListener listener,
                            final AetherPrincipal principal, final String id) {
                        return ExceptionalResponse.failure();
                    }

                    @Override
                    public ExceptionalResponse<List<AetherPersisted<MappingRecord>>> list(
                            final ExceptionalListener listener,
                            final AetherPrincipal principal) {
                        // The catalog must be non-empty or no mapping
                        // append is ever attempted and nothing fails.
                        final Instant seeded = Instant.parse("2026-12-01T15:00:00Z");
                        final AetherResourceMetadata metadata = new AetherResourceMetadata() {
                            @Override
                            public String id() {
                                return "map-seed";
                            }

                            @Override
                            public Instant createdAt() {
                                return seeded;
                            }

                            @Override
                            public Instant updatedAt() {
                                return seeded;
                            }

                            @Override
                            public String version() {
                                return "1";
                            }

                            @Override
                            public String createdBy() {
                                return "heed";
                            }

                            @Override
                            public String updatedBy() {
                                return "heed";
                            }
                        };
                        return ExceptionalResponse.success(List.of(new AetherPersisted<>() {
                            @Override
                            public AetherResourceMetadata metadata() {
                                return metadata;
                            }

                            @Override
                            public MappingRecord resource() {
                                return new MappingRecord("map-seed", "seed-entry", "st-1",
                                        "Focus work", seeded);
                            }
                        }));
                    }

                    @Override
                    public ExceptionalResponse<AetherPersisted<MappingRecord>> update(
                            final ExceptionalListener listener,
                            final AetherPrincipal principal, final String id,
                            final MappingRecord resource, final String version,
                            final UpdateOptions options) {
                        return ExceptionalResponse.failure();
                    }

                    @Override
                    public ExceptionalResponse<AetherAck> delete(
                            final ExceptionalListener listener,
                            final AetherPrincipal principal, final String id) {
                        return ExceptionalResponse.failure();
                    }
                });
        final DailySummarizer failingJob = new DailySummarizer(entries, failing,
                summaries, posts, WorkingHours.defaults(), CLOCK);

        final ExceptionalResponse<Integer> first = failingJob.summarize();
        assertTrue(first.wasNoError());
        // Both days have entries that map, so both fail on the forced
        // append failure; the pass stops at the first failed day and
        // leaves no watermark at all.
        assertEquals(Integer.valueOf(0), first.response());
        assertTrue(summaries.findAll().response().isEmpty());

        // The healthy job retries from the same point and succeeds.
        final ExceptionalResponse<Integer> retry = summarizer.summarize();
        assertTrue(retry.wasNoError());
        assertEquals(Integer.valueOf(2), retry.response());
        assertEquals(2, summaries.findAll().response().size());
    }

    private CheckInEntry entry(final String id, final String timestamp,
            final List<SubTaskSplit> splits) {
        final Instant at = Instant.parse(timestamp);
        return new CheckInEntry(id, at, CHICAGO, "notes for " + id,
                at.minus(Duration.ofMinutes(30)), at, splits, null, true);
    }

    private static MappingRecord findByEntry(final List<MappingRecord> records,
            final String entryId) {
        return records.stream()
                .filter(record -> record.entryId().equals(entryId))
                .findFirst()
                .orElseThrow();
    }
}
