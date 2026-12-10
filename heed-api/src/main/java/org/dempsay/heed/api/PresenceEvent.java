package org.dempsay.heed.api;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;

/**
 * A single machine-presence transition emitted by the agent.
 *
 * <p>The id is agent-generated so replays can be deduplicated (FR-12).
 * The timestamp is a UTC instant; the zone records where the event
 * happened so the service owns all working-hours math (PRD 5).
 *
 * @param id agent-generated unique id
 * @param type kind of transition
 * @param timestamp UTC instant of the transition
 * @param zone zone in which the transition occurred
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record PresenceEvent(String id, PresenceEventType type, Instant timestamp, ZoneId zone) {

    public PresenceEvent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(zone, "zone");
    }
}
