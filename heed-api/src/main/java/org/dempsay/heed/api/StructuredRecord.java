package org.dempsay.heed.api;

import java.time.Instant;
import java.util.Objects;

/**
 * An append-only record of one entry structured by the re-parse sweep.
 *
 * <p>The sweep never edits the append-only originals: a successful
 * re-parse appends this separate record referencing the entry id, the
 * same pattern as corrections and mapping records (FR-6). The entry id
 * keys the record — an entry is structured at most once — and the JSON
 * text is snapshotted at parse time so history does not drift.
 *
 * @param entryId id of the check-in entry that was structured
 * @param structured the structured record as JSON text
 * @param parsedAt UTC instant the re-parse succeeded
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record StructuredRecord(
        String entryId,
        String structured,
        Instant parsedAt) {

    public StructuredRecord {
        Objects.requireNonNull(entryId, "entryId");
        Objects.requireNonNull(structured, "structured");
        Objects.requireNonNull(parsedAt, "parsedAt");
    }
}
