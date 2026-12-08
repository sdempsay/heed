package org.dempsay.pulse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import org.dempsay.utils.exceptional.api.ExceptionalResponse;
import org.dempsay.utils.exceptional.api.ExceptionalSupplier;

/**
 * Handles {@code POST /entries}: a check-in record posted by the agent
 * (PRD 5.3).
 *
 * <p>Elapsed time is never taken from the wire: it derives from the
 * presence window the entry covers (FR-3), and an unknown elapsed field
 * fails parsing. Entries may carry no sub-task mapping (FR-11); a posted
 * {@code correctsId} appends a correction referencing the original entry
 * instead of editing it (FR-6). Ids the store has already seen are
 * dropped silently, so offline retries never double-count (FR-12).
 *
 * <p>Notes are parsed by Ollama with a short timeout; a down, slow, or
 * degraded model never drops the entry — the raw text is stored with
 * {@code parsed} false for the re-parse sweep (FR-4, FR-5).
 *
 * <p>Agent and Studio clocks are independent, so the endpoint applies a
 * clock-skew guard (PRD 5.3): an entry whose timestamp or window end is
 * later than {@code studioNow + maxClockSkew} means the agent clock has
 * run ahead, and the entry is rejected with 400 rather than silently
 * accepted or clamped.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class CheckInEntriesEndpoint implements HttpHandler {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final CheckInEntryStore store;
    private final Clock clock;
    private final Duration maxClockSkew;
    private final OllamaClient ollama;

    /**
     * Creates an endpoint persisting through the given store port.
     *
     * @param store check-in entry store to append through
     * @param clock clock supplying the current instant for the skew guard
     * @param maxClockSkew tolerated deviation between agent and Studio clocks
     * @param ollama client parsing the notes into structured records
     * @since 1.0.0
     */
    public CheckInEntriesEndpoint(final CheckInEntryStore store,
            final Clock clock, final Duration maxClockSkew, final OllamaClient ollama) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.maxClockSkew = Objects.requireNonNull(maxClockSkew, "maxClockSkew");
        this.ollama = Objects.requireNonNull(ollama, "ollama");
    }

    @Override
    public void handle(final HttpExchange exchange) throws IOException {
        final String body = new String(
                exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        final ExceptionalResponse<ValidatedEntry> validated = validateEntry(body);
        if (validated.wasError()) {
            send(exchange, 400);
            return;
        }
        if (isSkewed(validated.response())) {
            send(exchange, 400);
            return;
        }
        final ExceptionalResponse<List<CheckInEntry>> known =
                store.findById(validated.response().id());
        if (known.wasError()) {
            send(exchange, 500);
            return;
        }
        // A known id is a silent no-op so retries never double-count.
        if (!known.response().isEmpty()) {
            send(exchange, 200);
            return;
        }
        // Parsing runs only after the entry is known to be new; a down,
        // slow, or degraded model stores the raw text with parsed false
        // rather than dropping the entry (FR-4, FR-5).
        final boolean parsed = ollama.parseReply(validated.response().notes()).wasNoError();
        if (store.append(toEntry(validated.response(), parsed)).wasError()) {
            send(exchange, 500);
            return;
        }
        send(exchange, 200);
    }

    private static ExceptionalResponse<ValidatedEntry> validateEntry(final String body) {
        return ExceptionalSupplier.of(() -> {
            final EntryWire wire = MAPPER.readValue(body, EntryWire.class);
            // The window constructor rejects end-before-start; elapsed is
            // Duration.between(windowStart, windowEnd), never a wire value.
            final PresenceWindow window = new PresenceWindow(
                    Instant.parse(wire.windowStart()), Instant.parse(wire.windowEnd()));
            final List<SubTaskSplit> splits = Objects.isNull(wire.splits())
                    ? List.of()
                    : wire.splits().stream()
                            .map(split -> new SubTaskSplit(
                                    split.subTaskId(), Duration.ofMinutes(split.minutes())))
                            .toList();
            return new ValidatedEntry(wire.id(), Instant.parse(wire.timestamp()),
                    ZoneId.of(wire.zone()), wire.notes(), window, splits, wire.correctsId());
        }).execute();
    }

    /**
     * Returns whether the entry's timestamps are later than the Studio
     * clock plus the tolerated skew, meaning the agent clock has run
     * ahead (PRD 5.3).
     *
     * @param entry validated entry to check
     * @return true when the entry is future-dated beyond the tolerance
     * @since 1.0.0
     */
    private boolean isSkewed(final ValidatedEntry entry) {
        final Instant limit = clock.instant().plus(maxClockSkew);
        return entry.timestamp().isAfter(limit) || entry.window().end().isAfter(limit);
    }

    private static CheckInEntry toEntry(final ValidatedEntry validated,
            final boolean parsed) {
        return new CheckInEntry(
                validated.id(),
                validated.timestamp(),
                validated.zone(),
                validated.notes(),
                validated.window().start(),
                validated.window().end(),
                validated.splits(),
                validated.correctsId(),
                parsed);
    }

    private static void send(final HttpExchange exchange, final int status) throws IOException {
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }

    // Wire shape of one posted entry; string fields so a bad value fails
    // parsing instead of binding half-converted. An elapsed field is
    // unknown here and fails parsing by design (FR-3).
    record EntryWire(String id, String timestamp, String zone, String notes,
            String windowStart, String windowEnd, List<SplitWire> splits, String correctsId) {
    }

    record SplitWire(String subTaskId, Long minutes) {
    }

    // Wire fields validated and converted, before the Ollama parse
    // decides the parsed flag.
    private record ValidatedEntry(
            String id,
            Instant timestamp,
            ZoneId zone,
            String notes,
            PresenceWindow window,
            List<SubTaskSplit> splits,
            String correctsId) {

        private ValidatedEntry {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(timestamp, "timestamp");
            Objects.requireNonNull(zone, "zone");
            Objects.requireNonNull(notes, "notes");
            Objects.requireNonNull(window, "window");
            Objects.requireNonNull(splits, "splits");
        }
    }
}
