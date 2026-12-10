package org.dempsay.heed;

import java.time.Clock;
import java.util.List;
import java.util.Objects;

import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.heed.api.StructuredRecord;
import org.dempsay.heed.core.port.CheckInEntryStore;
import org.dempsay.heed.core.port.StructuredRecordStore;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Re-parse sweep (PRD 5.2, FR-4): once Ollama is back, revisits the
 * check-in entries stored with {@code parsed} false and re-attempts
 * parsing, so offline answers end up structured like the rest.
 *
 * <p>Append-only discipline (FR-6): the sweep never edits the
 * originals. A successful re-parse appends a {@link StructuredRecord}
 * referencing the entry id — the same pattern as corrections and
 * mapping records. A record that still fails to parse stays raw and is
 * retried on a later sweep; nothing is discarded. An entry that already
 * has a structured record is skipped, so repeated sweeps are idempotent
 * even though the original stays {@code parsed} false forever.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class ReparseSweep {

    private final CheckInEntryStore entries;
    private final StructuredRecordStore structured;
    private final OllamaClient ollama;
    private final Clock clock;

    /**
     * Creates a sweep over the given stores and client.
     *
     * @param entries check-in entry store holding the originals
     * @param structured store appending the structured records
     * @param ollama client re-attempting the parse
     * @param clock clock stamping the parse time
     * @since 1.0.0
     */
    public ReparseSweep(final CheckInEntryStore entries,
            final StructuredRecordStore structured, final OllamaClient ollama,
            final Clock clock) {
        this.entries = Objects.requireNonNull(entries, "entries");
        this.structured = Objects.requireNonNull(structured, "structured");
        this.ollama = Objects.requireNonNull(ollama, "ollama");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Runs one sweep.
     *
     * <p>Per-entry parse and append failures never abort the sweep: the
     * failed entry stays raw for the next sweep and the rest are still
     * processed.
     *
     * @return success wrapping the number of entries this sweep
     *     structured, or a failure response when a store read fails
     * @since 1.0.0
     */
    public ExceptionalResponse<Integer> sweep() {
        return entries.findAll().chain((listener, found) ->
                structured.findAll().chain((ignored, records) ->
                        ExceptionalResponse.success(structureAll(found, records))));
    }

    private int structureAll(final List<CheckInEntry> found,
            final List<StructuredRecord> records) {
        int structuredCount = 0;
        for (final CheckInEntry entry : found) {
            if (entry.parsed() || isStructured(entry.id(), records)) {
                continue;
            }
            final ExceptionalResponse<String> parsed = ollama.parseReply(entry.notes());
            if (parsed.wasNoError()
                    && structured.append(new StructuredRecord(
                            entry.id(), parsed.response(), clock.instant())).wasNoError()) {
                structuredCount++;
            }
        }
        return structuredCount;
    }

    private static boolean isStructured(final String entryId,
            final List<StructuredRecord> records) {
        return records.stream().anyMatch(record -> record.entryId().equals(entryId));
    }
}
