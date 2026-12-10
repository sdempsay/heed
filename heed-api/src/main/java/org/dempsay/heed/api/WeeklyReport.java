package org.dempsay.heed.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * The weekly rollup: planned SP sub-tasks with the time recorded
 * against each, plus unplanned time (FR-7, TODO item 12).
 *
 * <p>Planned sub-tasks come from the {@link SubTaskCatalog}. Each
 * sub-task's recorded time is the sum of its split minutes across
 * the week's entries; the title prefers the mapping-record snapshot
 * so history does not drift (FR-7). Unplanned time is the elapsed
 * minutes of entries that map to no known sub-task — entries with
 * no splits or naming a sub-task outside the catalog.
 *
 * @param weekStart first day of the week, inclusive, in the
 *     working-hours zone
 * @param weekEnd last day of the week, inclusive, in the
 *     working-hours zone
 * @param subTasks planned sub-tasks with recorded time, sorted by
 *     sub-task id
 * @param unplannedMinutes minutes in the week that map to no known
 *     sub-task
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record WeeklyReport(
        LocalDate weekStart,
        LocalDate weekEnd,
        List<SubTaskTime> subTasks,
        long unplannedMinutes) {

    public WeeklyReport {
        Objects.requireNonNull(weekStart, "weekStart");
        Objects.requireNonNull(weekEnd, "weekEnd");
        Objects.requireNonNull(subTasks, "subTasks");
        subTasks = List.copyOf(subTasks);
        if (weekEnd.isBefore(weekStart)) {
            throw new IllegalArgumentException("weekEnd must not be before weekStart");
        }
        if (unplannedMinutes < 0) {
            throw new IllegalArgumentException("unplannedMinutes must not be negative");
        }
    }

    /**
     * One planned sub-task with the time recorded against it during
     * the week.
     *
     * @param subTaskId SP sub-task id
     * @param subTaskTitle sub-task title: the mapping-record snapshot
     *     when one exists, otherwise the catalog's current title
     * @param recordedMinutes minutes recorded against this sub-task
     *     during the week; zero when none were recorded
     * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
     * @since 1.0.0
     */
    public record SubTaskTime(String subTaskId, String subTaskTitle, long recordedMinutes) {

        public SubTaskTime {
            Objects.requireNonNull(subTaskId, "subTaskId");
            Objects.requireNonNull(subTaskTitle, "subTaskTitle");
            if (recordedMinutes < 0) {
                throw new IllegalArgumentException("recordedMinutes must not be negative");
            }
        }
    }
}
