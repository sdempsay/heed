package org.dempsay.heed.core.service;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.heed.api.MappingRecord;
import org.dempsay.heed.api.SubTask;
import org.dempsay.heed.api.SubTaskSplit;
import org.dempsay.heed.api.WeeklyReport;
import org.dempsay.heed.api.WorkingHours;
import org.dempsay.heed.core.port.CheckInEntryStore;
import org.dempsay.heed.core.port.MappingRecordStore;
import org.dempsay.heed.core.port.Redaction;
import org.dempsay.heed.core.port.SubTaskCatalog;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * The weekly rollup service (TODO item 12, FR-7): maps the current
 * week's check-in entries to SP sub-tasks and reports the planned
 * sub-tasks with the time recorded against each, plus the unplanned
 * time in the week.
 *
 * <p>Week boundaries are expressed in the configured working-hours
 * zone: the week runs Monday through Sunday. An entry belongs to the
 * week when its timestamp falls in that window. The sub-task catalog
 * supplies the planned sub-tasks — a sub-task with no recorded time
 * still lists with zero. Recorded time is the sum of each sub-task's
 * split minutes across the week's entries; the title prefers the
 * mapping-record snapshot so history does not drift (FR-7).
 *
 * <p>Unplanned time is the elapsed minutes of entries that map to no
 * known sub-task: entries with no splits contribute their whole
 * window, and splits naming a sub-task outside the catalog contribute
 * their minutes.
 *
 * <p>The Markdown pitch artifact only leaves the machine once it has
 * passed the {@link Redaction} review gate: {@link #markdown(Redaction)}
 * answers a failure response when the review does not pass, and the
 * artifact is never handed off.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class WeeklyRollup {

    private final CheckInEntryStore entries;
    private final MappingRecordStore mappings;
    private final SubTaskCatalog catalog;
    private final WorkingHours workingHours;
    private final Clock clock;

    /**
     * Creates a rollup over the given stores.
     *
     * @param entries check-in entry store to read through
     * @param mappings mapping record store to read through
     * @param catalog sub-task catalog supplying the planned sub-tasks
     * @param workingHours working-hours window supplying the week zone
     * @param clock clock supplying the current instant
     * @since 1.0.0
     */
    public WeeklyRollup(final CheckInEntryStore entries,
            final MappingRecordStore mappings, final SubTaskCatalog catalog,
            final WorkingHours workingHours, final Clock clock) {
        this.entries = Objects.requireNonNull(entries, "entries");
        this.mappings = Objects.requireNonNull(mappings, "mappings");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.workingHours = Objects.requireNonNull(workingHours, "workingHours");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Computes the current week's rollup.
     *
     * @return success wrapping the rollup, or a failure response when
     *     a store or catalog read fails
     * @since 1.0.0
     */
    public ExceptionalResponse<WeeklyReport> rollup() {
        return entries.findAll().chain((listener, found) ->
                mappings.findAll().chain((ignored, mapped) ->
                        catalog.findAll().chain((ignored1, catalogued) ->
                                ExceptionalResponse.success(rollupWeek(
                                        found, mapped, catalogued)))));
    }

    /**
     * Renders the Markdown pitch artifact and passes it through the
     * review/redact gate before it leaves the machine (FR-7).
     *
     * @param redaction the review gate the artifact must pass
     * @return success wrapping the redacted artifact to release, or a
     *     failure response when a read fails or the review does not
     *     pass; the artifact is never handed off otherwise
     * @since 1.0.0
     */
    public ExceptionalResponse<String> markdown(final Redaction redaction) {
        Objects.requireNonNull(redaction, "redaction");
        return rollup().chain((listener, report) ->
                redaction.redact(render(report)));
    }

    private WeeklyReport rollupWeek(final List<CheckInEntry> found,
            final List<MappingRecord> mapped, final List<SubTask> catalogued) {
        final LocalDate today = LocalDate.ofInstant(clock.instant(),
                workingHours.zone());
        final LocalDate weekStart = today.with(DayOfWeek.MONDAY);
        final LocalDate weekEnd = weekStart.plusDays(6);
        final ZoneId zone = workingHours.zone();
        final List<CheckInEntry> weekEntries = found.stream()
                .filter(entry -> inWeek(entry.timestamp(), weekStart, zone))
                .toList();
        final Set<String> weekEntryIds = new HashSet<>();
        for (final CheckInEntry entry : weekEntries) {
            weekEntryIds.add(entry.id());
        }
        final Map<String, String> titles = new HashMap<>();
        for (final SubTask subTask : catalogued) {
            titles.put(subTask.id(), subTask.title());
        }
        // Snapshot titles from the mapping records of this week's
        // entries, newest first, so history does not drift (FR-7).
        final Map<String, String> snapshots = new HashMap<>();
        final List<MappingRecord> weekMappings = mapped.stream()
                .filter(record -> weekEntryIds.contains(record.entryId()))
                .sorted(Comparator.comparing(MappingRecord::mappedAt))
                .toList();
        for (final MappingRecord record : weekMappings) {
            snapshots.put(record.subTaskId(), record.subTaskTitle());
        }
        final Map<String, Long> recorded = new HashMap<>();
        long unplanned = 0;
        for (final CheckInEntry entry : weekEntries) {
            if (entry.splits().isEmpty()) {
                unplanned += elapsedMinutes(entry);
                continue;
            }
            for (final SubTaskSplit split : entry.splits()) {
                if (titles.containsKey(split.subTaskId())) {
                    recorded.merge(split.subTaskId(), split.minutes().toMinutes(),
                            Long::sum);
                } else {
                    unplanned += split.minutes().toMinutes();
                }
            }
        }
        final List<WeeklyReport.SubTaskTime> subTasks = new ArrayList<>();
        for (final SubTask subTask : catalogued) {
            subTasks.add(new WeeklyReport.SubTaskTime(subTask.id(),
                    snapshots.getOrDefault(subTask.id(), subTask.title()),
                    recorded.getOrDefault(subTask.id(), 0L)));
        }
        subTasks.sort(Comparator.comparing(WeeklyReport.SubTaskTime::subTaskId));
        return new WeeklyReport(weekStart, weekEnd, subTasks, unplanned);
    }

    private boolean inWeek(final Instant timestamp, final LocalDate weekStart,
            final ZoneId zone) {
        final LocalDate day = LocalDate.ofInstant(timestamp, zone);
        return !day.isBefore(weekStart) && !day.isAfter(weekStart.plusDays(6));
    }

    private long elapsedMinutes(final CheckInEntry entry) {
        return Duration.between(entry.windowStart(), entry.windowEnd()).toMinutes();
    }

    private static String render(final WeeklyReport report) {
        final StringBuilder builder = new StringBuilder();
        builder.append("# Week of ").append(report.weekStart())
                .append(" through ").append(report.weekEnd()).append('\n');
        for (final WeeklyReport.SubTaskTime subTask : report.subTasks()) {
            builder.append("- ").append(subTask.subTaskId()).append(" ")
                    .append(subTask.subTaskTitle()).append(": ")
                    .append(subTask.recordedMinutes()).append(" min recorded\n");
        }
        builder.append("- Unplanned: ").append(report.unplannedMinutes())
                .append(" min\n");
        return builder.toString();
    }
}