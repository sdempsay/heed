package org.dempsay.pulse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import org.dempsay.utils.exceptional.api.ExceptionalResponse;
import org.dempsay.utils.exceptional.api.ExceptionalSupplier;

/**
 * Handles {@code POST /events}: batched machine-presence transitions
 * reported by the agent (PRD 5.3).
 *
 * <p>Each event carries an agent-generated id; ids the store has
 * already seen are dropped silently, so offline retries never
 * double-count (FR-12). Events are accepted at any hour: presence
 * tracking is not bounded by working hours (FR-9).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class PresenceEventsEndpoint implements HttpHandler {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final PresenceEventStore store;

    /**
     * Creates an endpoint persisting through the given store port.
     *
     * @param store presence-event store to append through
     * @since 1.0.0
     */
    public PresenceEventsEndpoint(final PresenceEventStore store) {
        this.store = store;
    }

    @Override
    public void handle(final HttpExchange exchange) throws IOException {
        final String body = new String(
                exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        final ExceptionalResponse<List<PresenceEvent>> parsed = parseBatch(body);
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

    private static ExceptionalResponse<List<PresenceEvent>> parseBatch(final String body) {
        return ExceptionalSupplier.of(() -> MAPPER.readValue(body, PresenceEventWire[].class))
                .execute()
                .then(wires -> Arrays.stream(wires)
                        .map(PresenceEventsEndpoint::toEvent)
                        .toList());
    }

    private static PresenceEvent toEvent(final PresenceEventWire wire) {
        return new PresenceEvent(
                wire.id(),
                PresenceEventType.valueOf(wire.type().toUpperCase(Locale.ROOT)),
                Instant.parse(wire.timestamp()),
                ZoneId.of(wire.zone()));
    }

    private boolean persist(final List<PresenceEvent> events) {
        for (final PresenceEvent event : events) {
            final ExceptionalResponse<List<PresenceEvent>> known = store.findById(event.id());
            if (known.wasError()) {
                return false;
            }
            // A known id is a silent no-op so retries never double-count.
            if (known.response().isEmpty() && store.append(event).wasError()) {
                return false;
            }
        }
        return true;
    }

    private static void send(final HttpExchange exchange, final int status) throws IOException {
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }

    // Wire shape of one posted event; string fields so a bad value fails
    // parsing instead of binding half-converted.
    record PresenceEventWire(String id, String type, String timestamp, String zone) {
    }
}