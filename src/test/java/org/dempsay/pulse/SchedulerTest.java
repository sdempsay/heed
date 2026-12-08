package org.dempsay.pulse;

import static org.junit.Assert.assertEquals;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.junit.Test;

/**
 * Tests for {@link Scheduler}: every policy outcome and the working-hours
 * boundaries (TODO item 7, FR-1, FR-2, FR-8, FR-9).
 *
 * <p>All instants are 2026-12-07 (Monday) or 2026-12-11/12 (Friday or
 * Saturday) in {@code America/Chicago}, which is UTC-6 in December:
 * 14:00Z is 08:00 local and 23:00Z is 17:00 local.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class SchedulerTest {

    private static final ZoneId ZONE = ZoneId.of("America/Chicago");

    private final Scheduler scheduler = new Scheduler(WorkingHours.defaults());

    /**
     * With no observed events there is nothing to decide from: quiet.
     *
     * @since 1.0.0
     */
    @Test
    public void quietWithoutAnyEvents() {
        assertEquals(PromptPolicy.QUIET,
                scheduler.policy(Instant.parse("2026-12-07T18:00:00Z"), List.of(), List.of()));
    }

    /**
     * An idle machine is quiet even after 90 minutes of active presence:
     * the idle event already means idle beyond the threshold (FR-1).
     *
     * @since 1.0.0
     */
    @Test
    public void quietWhenMachineIsIdle() {
        assertEquals(PromptPolicy.QUIET, scheduler.policy(
                Instant.parse("2026-12-07T18:31:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-07T17:00:00Z"),
                        event(PresenceEventType.IDLE, "2026-12-07T18:30:00Z")),
                List.of()));
    }

    /**
     * A locked machine cannot be prompted, however much active presence
     * preceded the lock.
     *
     * @since 1.0.0
     */
    @Test
    public void quietWhenMachineIsLocked() {
        assertEquals(PromptPolicy.QUIET, scheduler.policy(
                Instant.parse("2026-12-07T18:01:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-07T17:00:00Z"),
                        event(PresenceEventType.LOCKED, "2026-12-07T18:00:00Z")),
                List.of()));
    }

    /**
     * 45 minutes of active presence since the first observed event (no
     * check-in yet): a check-in is due.
     *
     * @since 1.0.0
     */
    @Test
    public void asksAtCadenceBoundary() {
        assertEquals(PromptPolicy.ASK, scheduler.policy(
                Instant.parse("2026-12-07T18:45:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-07T18:00:00Z")),
                List.of()));
    }

    /**
     * One minute short of the cadence: quiet.
     *
     * @since 1.0.0
     */
    @Test
    public void quietJustBelowCadence() {
        assertEquals(PromptPolicy.QUIET, scheduler.policy(
                Instant.parse("2026-12-07T18:44:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-07T18:00:00Z")),
                List.of()));
    }

    /**
     * The cadence counts active presence, not wall clock: 49 minutes have
     * passed but 5 of them were idle, so only 44 count.
     *
     * @since 1.0.0
     */
    @Test
    public void countsOnlyActivePresenceNotWallClock() {
        assertEquals(PromptPolicy.QUIET, scheduler.policy(
                Instant.parse("2026-12-07T18:49:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-07T18:00:00Z"),
                        event(PresenceEventType.IDLE, "2026-12-07T18:05:00Z"),
                        event(PresenceEventType.ACTIVE, "2026-12-07T18:10:00Z")),
                List.of()));
    }

    /**
     * An active interval straddling the last check-in is clipped to the
     * window: active since 15:00 local, check-in at 16:00, now 16:45 —
     * the 45 minutes since the check-in meet the cadence.
     *
     * @since 1.0.0
     */
    @Test
    public void clipsActiveIntervalStraddlingCheckIn() {
        assertEquals(PromptPolicy.ASK, scheduler.policy(
                Instant.parse("2026-12-07T22:45:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-07T21:00:00Z")),
                List.of(entry("2026-12-07T22:00:00Z"))));
    }

    /**
     * A check-in resets the cadence: 75 minutes of active presence
     * overall, but the check-in at 16:10 local leaves 35 active since,
     * so quiet.
     *
     * @since 1.0.0
     */
    @Test
    public void checkInResetsCadence() {
        assertEquals(PromptPolicy.QUIET, scheduler.policy(
                Instant.parse("2026-12-07T22:45:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-07T21:30:00Z")),
                List.of(entry("2026-12-07T22:10:00Z"))));
    }

    /**
     * Locked for 31 minutes, then active: the recovery question is due,
     * ahead of the normal cadence (FR-2).
     *
     * @since 1.0.0
     */
    @Test
    public void awayRecoveryOnActiveReturn() {
        assertEquals(PromptPolicy.AWAY_RECOVERY, scheduler.policy(
                Instant.parse("2026-12-07T18:35:00Z"),
                List.of(event(PresenceEventType.LOCKED, "2026-12-07T18:00:00Z"),
                        event(PresenceEventType.ACTIVE, "2026-12-07T18:31:00Z")),
                List.of()));
    }

    /**
     * A wake after the away gap counts as a return, like an active event.
     *
     * @since 1.0.0
     */
    @Test
    public void awayRecoveryOnWokeReturn() {
        assertEquals(PromptPolicy.AWAY_RECOVERY, scheduler.policy(
                Instant.parse("2026-12-07T18:46:00Z"),
                List.of(event(PresenceEventType.LOCKED, "2026-12-07T18:00:00Z"),
                        event(PresenceEventType.WOKE, "2026-12-07T18:45:00Z")),
                List.of()));
    }

    /**
     * Exactly 30 minutes locked: the threshold is more than 30, so the
     * normal cadence applies — and is not met.
     *
     * @since 1.0.0
     */
    @Test
    public void quietWhenAwayGapIsExactlyThreshold() {
        assertEquals(PromptPolicy.QUIET, scheduler.policy(
                Instant.parse("2026-12-07T18:31:00Z"),
                List.of(event(PresenceEventType.LOCKED, "2026-12-07T18:00:00Z"),
                        event(PresenceEventType.ACTIVE, "2026-12-07T18:30:00Z")),
                List.of()));
    }

    /**
     * A check-in at the return instant covers the away window: the
     * recovery question is not due.
     *
     * @since 1.0.0
     */
    @Test
    public void quietWhenCheckInCoversAwayWindow() {
        assertEquals(PromptPolicy.QUIET, scheduler.policy(
                Instant.parse("2026-12-07T18:35:00Z"),
                List.of(event(PresenceEventType.LOCKED, "2026-12-07T18:00:00Z"),
                        event(PresenceEventType.ACTIVE, "2026-12-07T18:31:00Z")),
                List.of(entry("2026-12-07T18:31:00Z"))));
    }

    /**
     * Away recovery is an active-machine prompt: it applies at any hour,
     * including a weekend (FR-9).
     *
     * @since 1.0.0
     */
    @Test
    public void awayRecoveryAppliesAtAnyHour() {
        assertEquals(PromptPolicy.AWAY_RECOVERY, scheduler.policy(
                Instant.parse("2026-12-12T18:36:00Z"),
                List.of(event(PresenceEventType.LOCKED, "2026-12-12T18:00:00Z"),
                        event(PresenceEventType.ACTIVE, "2026-12-12T18:35:00Z")),
                List.of()));
    }

    /**
     * The working-hours start is inclusive: 08:00 local Monday sharp,
     * with 45 minutes of active presence preceding it.
     *
     * @since 1.0.0
     */
    @Test
    public void workingHoursStartIsInclusive() {
        assertEquals(PromptPolicy.ASK, scheduler.policy(
                Instant.parse("2026-12-07T14:00:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-07T13:15:00Z")),
                List.of()));
    }

    /**
     * The working-hours end is exclusive: 17:00 local sharp, so no
     * scheduled prompt however much active presence preceded it.
     *
     * @since 1.0.0
     */
    @Test
    public void workingHoursEndIsExclusive() {
        assertEquals(PromptPolicy.QUIET, scheduler.policy(
                Instant.parse("2026-12-07T23:00:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-07T22:00:00Z")),
                List.of()));
    }

    /**
     * Weekends are skipped: 45 minutes of active presence on a Saturday
     * local mid-morning, still quiet.
     *
     * @since 1.0.0
     */
    @Test
    public void weekendsAreSkipped() {
        assertEquals(PromptPolicy.QUIET, scheduler.policy(
                Instant.parse("2026-12-12T15:45:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-12T15:00:00Z")),
                List.of()));
    }

    /**
     * Before the window on a working day: an hour of active presence,
     * but the service never prompts on a schedule outside working hours.
     *
     * @since 1.0.0
     */
    @Test
    public void quietOutsideWorkingHoursEarlyMorning() {
        assertEquals(PromptPolicy.QUIET, scheduler.policy(
                Instant.parse("2026-12-11T12:00:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-11T11:00:00Z")),
                List.of()));
    }

    /**
     * Events arriving out of order are sorted by timestamp before the
     * decision: the latest event is the active return, not the locked
     * event listed last.
     *
     * @since 1.0.0
     */
    @Test
    public void eventsAreSortedByTimestampBeforeDeciding() {
        assertEquals(PromptPolicy.AWAY_RECOVERY, scheduler.policy(
                Instant.parse("2026-12-07T18:35:00Z"),
                List.of(event(PresenceEventType.ACTIVE, "2026-12-07T18:31:00Z"),
                        event(PresenceEventType.LOCKED, "2026-12-07T18:00:00Z")),
                List.of()));
    }

    private static PresenceEvent event(final PresenceEventType type, final String timestamp) {
        return new PresenceEvent(type + "@" + timestamp, type, Instant.parse(timestamp), ZONE);
    }

    private static CheckInEntry entry(final String timestamp) {
        final Instant at = Instant.parse(timestamp);
        return new CheckInEntry("entry@" + timestamp, at, ZONE, "", at, at, List.of(), null);
    }
}