package org.dempsay.pulse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class CheckInEntriesEndpoint implements HttpHandler {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final CheckInEntryStore store;

    /**
     * Creates an endpoint persisting through the given store port.
     *
     * @param store check-in entry store to append through
     * @since 1.0.0
     */
    public CheckInEntriesEndpoint(final CheckInEntryStore store) {
        this.store = store;
    }

    @Override
    public void handle(final HttpExchange exchange) throws IOException {
        final String body = new String(
                exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        final ExceptionalResponse<CheckInEntry> parsed = parseEntry(body);
        if (parsed.wasError()) {
            send(exchange, 400);
            return;
        }
        if (!persist(parsed.response())) {
            send(exchange, 500);
            return;
        }
        send(exchange, 200);
    }

    private static ExceptionalResponse<CheckInEntry> parseEntry(final String body) {
        return ExceptionalSupplier.of(() -> toEntry(MAPPER.readValue(body, EntryWire.class)))
                .execute();
    }

    private static CheckInEntry toEntry(final EntryWire wire) {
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
        return new CheckInEntry(
                wire.id(),
                Instant.parse(wire.timestamp()),
                ZoneId.of(wire.zone()),
                wire.notes(),
                window.start(),
                window.end(),
                splits,
                wire.correctsId());
    }

    private boolean persist(final CheckInEntry entry) {
        final ExceptionalResponse<List<CheckInEntry>> known = store.findById(entry.id());
        if (known.wasError()) {
            return false;
        }
        // A known id is a silent no-op so retries never double-count.
        if (!known.response().isEmpty()) {
            return true;
        }
        return !store.append(entry).wasError();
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
}
