package org.dempsay.heed.api;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;

/**
 * A one-tap reply posted by the agent in place of a free-text check-in
 * (FR-2).
 *
 * <p>Replies are stored first and honored by the scheduler: a
 * {@link ReplyKind#SNOOZE_15} reply suppresses all prompts for 15 minutes,
 * and an {@link ReplyKind#IN_A_MEETING} reply holds scheduled check-in
 * prompts until the next check-in entry is posted.
 *
 * @param id unique reply id
 * @param kind one-tap reply kind
 * @param timestamp UTC instant the reply was sent
 * @param zone zone in which the reply was sent
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record PromptReply(
        String id,
        ReplyKind kind,
        Instant timestamp,
        ZoneId zone) {

    public PromptReply {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(zone, "zone");
    }
}
