package org.dempsay.heed.api;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

/**
 * A check-in entry recorded through the service.
 *
 * <p>Entries are stored first and mapped later (FR-11); the split list may be
 * empty when no sub-task mapping is known. Elapsed time derives from the
 * presence window (FR-3). A correction appends a new entry whose
 * {@code correctsId} references the original entry id (FR-6) — original
 * entries are never edited or deleted.
 *
 * <p>Notes are parsed by Ollama into structured records; when the model
 * is unreachable, slow, or returns an unparseable reply, the raw text is
 * stored with {@code parsed} false and never dropped (FR-4, FR-5), so a
 * re-parse sweep can structure it once Ollama is back.
 *
 * @param id unique entry id
 * @param timestamp UTC instant of the check-in
 * @param zone zone in which the check-in happened
 * @param notes free-text notes captured with the check-in; may be
 *     empty when the check-in carried none
 * @param windowStart start of the presence window the entry covers
 * @param windowEnd end of the presence window the entry covers
 * @param splits sub-task allocations within the window; may be empty
 * @param correctsId id of the entry being corrected, or {@code null}
 * @param parsed whether Ollama parsed the notes into a structured
 *     record; false when the raw text awaits the re-parse sweep
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record CheckInEntry(
        String id,
        Instant timestamp,
        ZoneId zone,
        String notes,
        Instant windowStart,
        Instant windowEnd,
        List<SubTaskSplit> splits,
        String correctsId,
        boolean parsed) {

    public CheckInEntry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(notes, "notes");
        Objects.requireNonNull(windowStart, "windowStart");
        Objects.requireNonNull(windowEnd, "windowEnd");
        Objects.requireNonNull(splits, "splits");
        splits = List.copyOf(splits);
    }
}
