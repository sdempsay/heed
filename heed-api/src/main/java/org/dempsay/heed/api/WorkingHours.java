package org.dempsay.heed.api;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Set;

/**
 * Configured working-hours window used by the scheduler.
 *
 * @param days days on which the window applies
 * @param start window start, local to {@code zone}
 * @param end window end, local to {@code zone}
 * @param zone zone in which the window is expressed
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record WorkingHours(Set<DayOfWeek> days, LocalTime start, LocalTime end, ZoneId zone) {

    public WorkingHours {
        days = Set.copyOf(days);
    }

    /**
     * Returns the default window: Mon-Fri 08:00-17:00 {@code America/Chicago}.
     *
     * @return the default working-hours window
     * @since 1.0.0
     */
    public static WorkingHours defaults() {
        return new WorkingHours(
                EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                        DayOfWeek.THURSDAY, DayOfWeek.FRIDAY),
                LocalTime.of(8, 0),
                LocalTime.of(17, 0),
                ZoneId.of("America/Chicago"));
    }
}
