package org.dempsay.heed.core.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.heed.api.DailySummary;
import org.dempsay.heed.api.MappingRecord;
import org.dempsay.heed.api.SubTask;
import org.dempsay.heed.api.SubTaskSplit;
import org.dempsay.heed.api.UnmatchedPost;
import org.dempsay.heed.api.WorkingHours;
import org.dempsay.heed.core.port.CheckInEntryStore;
import org.dempsay.heed.core.port.DailySummaryStore;
import org.dempsay.heed.core.port.MappingRecordStore;
import org.dempsay.heed.core.port.SubTaskCatalog;
import org.dempsay.heed.core.port.UnmatchedPostStore;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Daily summarization job (FR-11): maps the previous day's check-in
 * hits to SP sub-tasks and batches the day's unmatched work into one
 * no-carrier post. Triggered by the first active event of the day
 * (wired into {@link PresenceEventsEndpoint}) and catching up for any
 * missed days, so a service that was down owes nothing when it
 * returns.
 *
 * <p>Day boundaries are expressed in the configured working-hours
 * zone; today is never summarized — it is owed by the next day's run.
 * Each summarized day leaves a {@link DailySummary} watermark, the
 * only trace of a day with no entries, and the watermark is what a
 * catch-up run reads to know which days are still owed.
 *
 * <p>Mapping is read-only toward the sub-tasks (PRD 4): the known
 * sub-task catalog comes from the {@link SubTaskCatalog} port — a
 * read-only Jira client in production, a fake in tests — so the job
 * never depends on Jira being reachable to know which sub-tasks
 * exist. Jira is optional: a null catalog means Jira is unconfigured,
 * and the job then derives the known sub-tasks from the mapping
 * history itself. An entry whose splits name a sub-task outside the
 * catalog, or an entry with no splits at all, is unmatched work
 * batched into the day's post. Mapping records and the post are
 * appended, never edits (FR-6); a day is watermarked only when every
 * one of its records appended, so a failed day is retried on the next
 * run without duplicating records.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class DailySummarizer {

    private final CheckInEntryStore entries;
    private final MappingRecordStore mappings;
    private final SubTaskCatalog catalog;
    private final DailySummaryStore summaries;
    private final UnmatchedPostStore posts;
    private final WorkingHours workingHours;
    private final Clock clock;

    /**
     * Creates a job over the given stores.
     *
     * @param entries check-in entry store holding the day's entries
     * @param mappings store appending the mapping records
     * @param catalog sub-task catalog holding the known sub-tasks, or
     *     null when Jira is unconfigured — the job then derives the
     *     known sub-tasks from the mapping history
     * @param summaries store appending the daily watermarks
     * @param posts store appending the no-carrier posts
     * @param workingHours working-hours window supplying the day-boundary zone
     * @param clock clock stamping the record times
     * @since 1.0.0
     */
    public DailySummarizer(final CheckInEntryStore entries,
            final MappingRecordStore mappings, final SubTaskCatalog catalog,
            final DailySummaryStore summaries,
            final UnmatchedPostStore posts, final WorkingHours workingHours,
            final Clock clock) {
        this.entries = Objects.requireNonNull(entries, "entries");
        this.mappings = Objects.requireNonNull(mappings, "mappings");
        this.catalog = catalog;
        this.summaries = Objects.requireNonNull(summaries, "summaries");
        this.posts = Objects.requireNonNull(posts, "posts");
        this.workingHours = Objects.requireNonNull(workingHours, "workingHours");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Runs one catch-up pass.
     *
     * <p>Summarizes every owed day — from the day after the latest
     * watermark (or, bootstrapping, the day of the oldest entry) up to
     * yesterday in the working-hours zone. Per-record append failures
     * stop the pass at the failed day: the failed day is left
     * unwatermarked and retried on the next run, and no later day is
     * summarized ahead of it; store or catalog read failures travel as
     * failure responses with nothing written.
     *
     * @return success wrapping the number of days this pass
     *     summarized, or a failure response when a store or catalog
     *     read fails
     * @since 1.0.0
     */
    public ExceptionalResponse<Integer> summarize() {
        if (Objects.isNull(catalog)) {
            // Jira unconfigured: no catalog read; summarizeDays takes
            // the titles from the mapping history itself.
            return entries.findAll().chain((listener, found) ->
                    mappings.findAll().chain((ignored, mapped) ->
                            summaries.findAll().chain((ignored1, watermarks) ->
                                    posts.findAll().chain((ignored2, storedPosts) ->
                                            ExceptionalResponse.success(summarizeDays(
                                                    found, mapped, null, watermarks,
                                                    storedPosts))))));
        }
        return entries.findAll().chain((listener, found) ->
                mappings.findAll().chain((ignored, mapped) ->
                        catalog.findAll().chain((ignored1, catalogued) ->
                                summaries.findAll().chain((ignored2, watermarks) ->
                                        posts.findAll().chain((ignored3, storedPosts) ->
                                                ExceptionalResponse.success(summarizeDays(
                                                        found, mapped, catalogued, watermarks,
                                                        storedPosts)))))));
    }

    private int summarizeDays(final List<CheckInEntry> found,
            final List<MappingRecord> mapped, final List<SubTask> catalogued,
            final List<DailySummary> watermarks,
            final List<UnmatchedPost> storedPosts) {
        final LocalDate today = dayOf(clock.instant());
        final LocalDate first = firstOwedDay(found, watermarks);
        if (first == null) {
            return 0;
        }
        // Known sub-task catalog: sub-task id to current title, from
        // the catalog port (PRD 4 read-only mapping). Mapping history
        // still supplies the retry-dedup keys; with no catalog (Jira
        // unconfigured) the mapping history is the title source itself,
        // latest mappedAt winning per sub-task.
        final Map<String, String> titles = new HashMap<>();
        if (Objects.isNull(catalogued)) {
            // Latest mappedAt wins per sub-task; records arrive in
            // snapshot (append) order, but mappedAt decides.
            final Map<String, Instant> latestAt = new HashMap<>();
            for (final MappingRecord record : mapped) {
                final Instant at = latestAt.get(record.subTaskId());
                if (Objects.isNull(at) || record.mappedAt().isAfter(at)) {
                    latestAt.put(record.subTaskId(), record.mappedAt());
                    titles.put(record.subTaskId(), record.subTaskTitle());
                }
            }
        } else {
            for (final SubTask subTask : catalogued) {
                titles.put(subTask.id(), subTask.title());
            }
        }
        final Set<String> mappedKeys = new HashSet<>();
        for (final MappingRecord record : mapped) {
            mappedKeys.add(mappedKey(record.entryId(), record.subTaskId()));
        }
        int days = 0;
        for (LocalDate day = first; day.isBefore(today); day = day.plusDays(1)) {
            if (!summarizeDay(day, entriesFor(day, found), titles, mappedKeys,
                    storedPosts)) {
                // Stop at the first failed day: a later day must not
                // overtake it, or the failed day is lost for good.
                // The next run retries from the same point.
                break;
            }
            days++;
        }
        return days;
    }

    private LocalDate firstOwedDay(final List<CheckInEntry> found,
            final List<DailySummary> watermarks) {
        final Optional<LocalDate> last = watermarks.stream()
                .map(DailySummary::day)
                .max(LocalDate::compareTo);
        if (last.isPresent()) {
            return last.get().plusDays(1);
        }
        // Bootstrap: start from the day of the oldest entry; with no
        // entries at all there is nothing to summarize.
        return found.stream()
                .map(entry -> dayOf(entry.timestamp()))
                .min(LocalDate::compareTo)
                .orElse(null);
    }

    private boolean summarizeDay(final LocalDate day, final List<CheckInEntry> dayEntries,
            final Map<String, String> titles, final Set<String> mappedKeys,
            final List<UnmatchedPost> storedPosts) {
        final List<String> unmatched = new ArrayList<>();
        boolean appended = true;
        for (final CheckInEntry entry : dayEntries) {
            if (entry.splits().isEmpty()) {
                unmatched.add(entry.id());
                continue;
            }
            boolean known = true;
            for (final SubTaskSplit split : entry.splits()) {
                final String title = titles.get(split.subTaskId());
                if (title == null) {
                    // A sub-task outside the catalog is work to add,
                    // batched into the day's post.
                    known = false;
                    continue;
                }
                final String key = mappedKey(entry.id(), split.subTaskId());
                if (mappedKeys.contains(key)) {
                    continue;
                }
                final MappingRecord record = new MappingRecord(UUID.randomUUID().toString(),
                        entry.id(), split.subTaskId(), title, clock.instant());
                if (mappings.append(record).wasNoError()) {
                    mappedKeys.add(key);
                } else {
                    appended = false;
                }
            }
            if (!known) {
                unmatched.add(entry.id());
            }
        }
        if (!unmatched.isEmpty() && !hasPostFor(day, storedPosts)
                && posts.append(new UnmatchedPost(UUID.randomUUID().toString(), day,
                        unmatched, clock.instant())).wasError()) {
            appended = false;
        }
        if (!appended) {
            // No watermark: the next run retries this day; the dedup
            // keys keep the retry from duplicating records.
            return false;
        }
        return summaries.append(new DailySummary(UUID.randomUUID().toString(), day,
                clock.instant())).wasNoError();
    }

    private LocalDate dayOf(final Instant timestamp) {
        return LocalDate.ofInstant(timestamp, workingHours.zone());
    }

    private List<CheckInEntry> entriesFor(final LocalDate day,
            final List<CheckInEntry> found) {
        return found.stream()
                .filter(entry -> dayOf(entry.timestamp()).isEqual(day))
                .toList();
    }

    private static String mappedKey(final String entryId, final String subTaskId) {
        return entryId + "|" + subTaskId;
    }

    private static boolean hasPostFor(final LocalDate day,
            final List<UnmatchedPost> storedPosts) {
        return storedPosts.stream().anyMatch(post -> post.day().isEqual(day));
    }
}
