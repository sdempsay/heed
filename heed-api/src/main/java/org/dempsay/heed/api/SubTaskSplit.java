package org.dempsay.heed.api;

import java.time.Duration;
import java.util.Objects;

/**
 * One sub-task allocation within a check-in entry's presence window.
 *
 * <p>An entry may carry several splits so a window spanning two tasks is
 * not misattributed (FR-14).
 *
 * @param subTaskId SP sub-task the time is attributed to
 * @param minutes time spent on the sub-task within the window
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record SubTaskSplit(String subTaskId, Duration minutes) {

    public SubTaskSplit {
        Objects.requireNonNull(subTaskId, "subTaskId");
        Objects.requireNonNull(minutes, "minutes");
        if (minutes.isNegative()) {
            throw new IllegalArgumentException("minutes must not be negative");
        }
    }
}
