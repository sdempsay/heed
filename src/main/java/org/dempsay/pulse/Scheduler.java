package org.dempsay.pulse;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Prompt scheduler (PRD 5.2, FR-1, FR-2, FR-8, FR-9): decides the
 * prompt policy from observed presence events and check-in entries.
 *
 * <p>Pure computation: the caller supplies the current instant, the
 * observed events, and the recorded entries; the service owns all
 * working-hours math. Policies evaluate in this order:
 *
 * <ol>
 *   <li>No observed events, or the machine is currently idle or locked:
 *   {@code quiet}. A locked machine cannot be prompted, and an idle
 *   event already means idle beyond the configured threshold (FR-1),
 *   which suppresses prompts.</li>
 *   <li>Return from away: an {@code active} or {@code woke} event
 *   following a {@code locked} gap of more than {@link #AWAY_THRESHOLD},
 *   not yet covered by a check-in entry, yields {@code away-recovery}
 *   (FR-2). This is an active-machine prompt, so it applies at any hour,
 *   including weekends and outside working hours (FR-9).</li>
 *   <li>Outside the configured working-hours window — weekends skipped:
 *   {@code quiet}. The service never prompts on a schedule outside
 *   working hours (FR-8, FR-9). The window start is inclusive and the
 *   end is exclusive.</li>
 *   <li>Cadence: {@link #CADENCE} of active presence since the last
 *   check-in — counted on the observed-event timeline, not wall clock,
 *   with intervals clipped to the window — yields {@code ask};
 *   otherwise {@code quiet}. Before the first check-in, cadence counts
 *   from the first observed event.</li>
 * </ol>
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class Scheduler {

    /** Active presence that makes a check-in due. */
    public static final Duration CADENCE = Duration.ofMinutes(45);

    /** Away gap beyond which a return triggers the recovery question. */
    public static final Duration AWAY_THRESHOLD = Duration.ofMinutes(30);

    private final WorkingHours workingHours;

    /**
     * Creates a scheduler for the given working-hours window.
     *
     * @param workingHours window gating scheduled prompts
     * @since 1.0.0
     */
    public Scheduler(final WorkingHours workingHours) {
        this.workingHours = Objects.requireNonNull(workingHours, "workingHours");
    }

    /**
     * Decides the prompt policy at the given instant.
     *
     * @param studioNow current instant on the Studio clock
     * @param events observed presence events; may be empty
     * @param entries recorded check-in entries; may be empty
     * @return the prompt policy for this instant
     * @since 1.0.0
     */
    public PromptPolicy policy(final Instant studioNow,
            final List<PresenceEvent> events,
            final List<CheckInEntry> entries) {
        Objects.requireNonNull(studioNow, "studioNow");
        Objects.requireNonNull(events, "events");
        Objects.requireNonNull(entries, "entries");
        if (events.isEmpty()) {
            return PromptPolicy.QUIET;
        }
        final List<PresenceEvent> ordered = events.stream()
                .sorted(Comparator.comparing(PresenceEvent::timestamp))
                .toList();
        final PresenceEvent latest = ordered.get(ordered.size() - 1);
        if (latest.type() == PresenceEventType.IDLE
                || latest.type() == PresenceEventType.LOCKED) {
            return PromptPolicy.QUIET;
        }
        if (awayRecoveryDue(ordered, entries)) {
            return PromptPolicy.AWAY_RECOVERY;
        }
        if (!withinWorkingHours(studioNow)) {
            return PromptPolicy.QUIET;
        }
        final Instant since = lastCheckIn(entries)
                .orElseGet(() -> ordered.get(0).timestamp());
        final Duration active = activePresence(ordered, since, studioNow);
        return active.compareTo(CADENCE) >= 0 ? PromptPolicy.ASK : PromptPolicy.QUIET;
    }

    private static Optional<Instant> lastCheckIn(final List<CheckInEntry> entries) {
        return entries.stream()
                .map(CheckInEntry::timestamp)
                .max(Instant::compareTo);
    }

    private static boolean awayRecoveryDue(final List<PresenceEvent> ordered,
            final List<CheckInEntry> entries) {
        PresenceEvent lastLocked = null;
        for (final PresenceEvent event : ordered) {
            if (event.type() == PresenceEventType.LOCKED) {
                lastLocked = event;
            }
        }
        if (Objects.isNull(lastLocked)) {
            return false;
        }
        PresenceEvent returned = null;
        for (final PresenceEvent event : ordered) {
            if (event.timestamp().isAfter(lastLocked.timestamp())
                    && (event.type() == PresenceEventType.ACTIVE
                            || event.type() == PresenceEventType.WOKE)) {
                returned = event;
                break;
            }
        }
        if (Objects.isNull(returned) || Duration.between(lastLocked.timestamp(),
                returned.timestamp()).compareTo(AWAY_THRESHOLD) <= 0) {
            return false;
        }
        // A check-in at or after the return covers the away window.
        final Instant returnAt = returned.timestamp();
        return entries.stream()
                .noneMatch(entry -> !entry.timestamp().isBefore(returnAt));
    }

    private boolean withinWorkingHours(final Instant studioNow) {
        final ZonedDateTime local = studioNow.atZone(workingHours.zone());
        if (!workingHours.days().contains(local.getDayOfWeek())) {
            return false;
        }
        final LocalTime time = local.toLocalTime();
        return !time.isBefore(workingHours.start()) && time.isBefore(workingHours.end());
    }

    private static Duration activePresence(final List<PresenceEvent> ordered,
            final Instant since, final Instant until) {
        Duration active = Duration.ZERO;
        Instant activeStart = null;
        for (final PresenceEvent event : ordered) {
            if (event.type() == PresenceEventType.ACTIVE) {
                if (Objects.isNull(activeStart)) {
                    activeStart = event.timestamp();
                }
            } else if (event.type() != PresenceEventType.WOKE && Objects.nonNull(activeStart)) {
                active = active.plus(activeSlice(activeStart, event.timestamp(), since, until));
                activeStart = null;
            }
        }
        if (Objects.nonNull(activeStart)) {
            active = active.plus(activeSlice(activeStart, until, since, until));
        }
        return active;
    }

    private static Duration activeSlice(final Instant start, final Instant end,
            final Instant since, final Instant until) {
        final Instant from = start.isBefore(since) ? since : start;
        final Instant to = end.isAfter(until) ? until : end;
        return to.isAfter(from) ? Duration.between(from, to) : Duration.ZERO;
    }
}
