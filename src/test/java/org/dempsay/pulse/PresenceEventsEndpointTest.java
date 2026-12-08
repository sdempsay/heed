package org.dempsay.pulse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.aether.store.memory.InMemoryAetherResourceStore;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link PresenceEventsEndpoint}: batch acceptance, id
 * dedup, and all-day acceptance (TODO item 5, FR-9, FR-12).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class PresenceEventsEndpointTest {

    private AetherPresenceEventStore store;
    private HttpAdapter adapter;

    /**
     * Starts the adapter over a fresh in-memory event store.
     *
     * @since 1.0.0
     */
    @Before
    public void setUp() {
        final AetherResourceStore<PresenceEvent> eventStore = new InMemoryAetherResourceStore<>();
        store = new AetherPresenceEventStore(eventStore);
        final ExceptionalResponse<HttpAdapter> started = HttpAdapter.start(new HeedConfig(
                InetAddress.getLoopbackAddress(),
                0,
                WorkingHours.defaults(),
                HeedConfig.DEFAULT_OLLAMA_URL,
                "test-api-key",
                HeedConfig.DEFAULT_IDLE_THRESHOLD,
                HeedConfig.DEFAULT_MAX_CLOCK_SKEW));
        assertTrue(started.wasNoError());
        adapter = started.response();
        adapter.createContext("/events", new PresenceEventsEndpoint(store));
    }

    /**
     * Stops the adapter after each test.
     *
     * @since 1.0.0
     */
    @After
    public void tearDown() {
        adapter.close();
    }

    /**
     * Accepts a batch of transitions and persists each event through
     * the store port.
     *
     * @since 1.0.0
     */
    @Test
    public void acceptsBatchedTransitions() throws Exception {
        final String batch = """
                [
                  {"id": "evt-1", "type": "active", "timestamp": "2026-12-07T14:00:00Z", "zone": "America/Chicago"},
                  {"id": "evt-2", "type": "idle", "timestamp": "2026-12-07T14:15:00Z", "zone": "America/Chicago"},
                  {"id": "evt-3", "type": "locked", "timestamp": "2026-12-07T18:30:00Z", "zone": "America/Chicago"},
                  {"id": "evt-4", "type": "woke", "timestamp": "2026-12-08T08:05:00Z", "zone": "America/Chicago"}
                ]
                """;

        assertEquals(200, post(batch, "test-api-key"));

        final ExceptionalResponse<List<PresenceEvent>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(List.of("evt-1", "evt-2", "evt-3", "evt-4"),
                all.response().stream().map(PresenceEvent::id).toList());
    }

    /**
     * Replaying the same batch is a silent no-op: ids already stored
     * are not appended again (FR-12).
     *
     * @since 1.0.0
     */
    @Test
    public void replayingBatchTwiceIsSilentlyDeduplicated() throws Exception {
        final String batch = """
                [
                  {"id": "evt-1", "type": "active", "timestamp": "2026-12-07T14:00:00Z", "zone": "America/Chicago"},
                  {"id": "evt-2", "type": "idle", "timestamp": "2026-12-07T14:15:00Z", "zone": "America/Chicago"},
                  {"id": "evt-3", "type": "locked", "timestamp": "2026-12-07T18:30:00Z", "zone": "America/Chicago"}
                ]
                """;

        assertEquals(200, post(batch, "test-api-key"));
        assertEquals(200, post(batch, "test-api-key"));

        final ExceptionalResponse<List<PresenceEvent>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(3, all.response().size());
    }

    /**
     * Accepts events outside working hours — a weekend batch is stored
     * like any other (FR-9).
     *
     * @since 1.0.0
     */
    @Test
    public void acceptsEventsOutsideWorkingHours() throws Exception {
        // Saturday 2026-12-12 in Chicago: outside the Mon-Fri window.
        final String batch = """
                [{"id": "evt-wknd", "type": "active", "timestamp": "2026-12-12T15:00:00Z", "zone": "America/Chicago"}]
                """;

        assertEquals(200, post(batch, "test-api-key"));

        final ExceptionalResponse<List<PresenceEvent>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(1, all.response().size());
        assertEquals(Instant.parse("2026-12-12T15:00:00Z"), all.response().get(0).timestamp());
    }

    /**
     * Requests without a valid API key are rejected with 401 before the
     * handler runs.
     *
     * @since 1.0.0
     */
    @Test
    public void requiresApiKey() throws Exception {
        final String batch = """
                [{"id": "evt-1", "type": "active", "timestamp": "2026-12-07T14:00:00Z", "zone": "America/Chicago"}]
                """;

        assertEquals(401, post(batch, null));
        assertEquals(401, post(batch, "wrong-key"));
        assertEquals(200, post(batch, "test-api-key"));

        final ExceptionalResponse<List<PresenceEvent>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(1, all.response().size());
    }

    /**
     * A batch that fails to parse is rejected with 400 and nothing is
     * stored.
     *
     * @since 1.0.0
     */
    @Test
    public void rejectsMalformedBatch() throws Exception {
        assertEquals(400, post("not json", "test-api-key"));
        assertEquals(400, post("""
                [{"id": "evt-1", "type": "frobnicate", "timestamp": "2026-12-07T14:00:00Z", "zone": "America/Chicago"}]
                """, "test-api-key"));

        final ExceptionalResponse<List<PresenceEvent>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertTrue(all.response().isEmpty());
    }

    private int post(final String body, final String apiKey) throws Exception {
        final HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(
                "http://" + adapter.address().getHostString()
                        + ":" + adapter.address().getPort() + "/events"))
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (Objects.nonNull(apiKey)) {
            builder.header(ApiKeys.HEADER, apiKey);
        }
        final HttpResponse<Void> response = HttpClient.newHttpClient()
                .send(builder.build(), HttpResponse.BodyHandlers.discarding());
        return response.statusCode();
    }
}