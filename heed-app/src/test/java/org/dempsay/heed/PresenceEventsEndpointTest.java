package org.dempsay.heed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.aether.store.memory.InMemoryAetherResourceStore;
import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.heed.api.DailySummary;
import org.dempsay.heed.api.PresenceEvent;
import org.dempsay.heed.api.WorkingHours;
import org.dempsay.heed.core.config.HeedConfig;
import org.dempsay.heed.core.service.DailySummarizer;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link PresenceEventsEndpoint}: batch acceptance, id
 * dedup, all-day acceptance, and the non-POST 405 guard (TODO
 * item 5, FR-9, FR-12).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class PresenceEventsEndpointTest {

    private AetherPresenceEventStore store;
    private AetherCheckInEntryStore checkInEntries;
    private AetherDailySummaryStore summaries;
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
        // Fixed clock well after the fixture timestamps so the skew guard
        // does not reject them; the skew test uses its own adapter.
        final ExceptionalResponse<HttpAdapter> started = HttpAdapter.start(new HeedConfig(
                InetAddress.getLoopbackAddress(),
                0,
                WorkingHours.defaults(),
                HeedConfig.DEFAULT_OLLAMA_URL,
                "test-api-key",
                HeedConfig.DEFAULT_IDLE_THRESHOLD,
                HeedConfig.DEFAULT_MAX_CLOCK_SKEW,
                HeedConfig.DEFAULT_INPUT_LULL));
        assertTrue(started.wasNoError());
        adapter = started.response();
        final Clock now = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC);
        checkInEntries = new AetherCheckInEntryStore(new InMemoryAetherResourceStore<>());
        summaries = new AetherDailySummaryStore(new InMemoryAetherResourceStore<>());
        adapter.createContext("/events", new PresenceEventsEndpoint(store, now,
                HeedConfig.DEFAULT_MAX_CLOCK_SKEW,
                new DailySummarizer(checkInEntries,
                        new AetherMappingRecordStore(new InMemoryAetherResourceStore<>()),
                        new FakeSubTaskCatalog(),
                        summaries,
                        new AetherUnmatchedPostStore(new InMemoryAetherResourceStore<>()),
                        WorkingHours.defaults(), now)));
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
     * Any method other than POST is rejected with 405 before the body
     * is read or parsed: a GET no longer reaches the parser and gets a
     * 400. The response carries the contract's {@code Allow} header
     * and an empty body, and authentication still runs first.
     *
     * @since 1.0.0
     */
    @Test
    public void rejectsNonPostMethodWith405() throws Exception {
        // Authentication precedes the method check.
        assertEquals(401, get(null).statusCode());

        final HttpResponse<String> response = get("test-api-key");
        assertEquals(405, response.statusCode());
        assertEquals("POST", response.headers().firstValue("Allow").orElse(""));
        assertEquals("", response.body());

        final ExceptionalResponse<List<PresenceEvent>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertTrue(all.response().isEmpty());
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

    /**
     * A batch containing an event future-dated beyond the tolerated
     * clock skew is rejected with 400 and nothing is stored (PRD 5.3).
     *
     * @since 1.0.0
     */
    @Test
    public void rejectsBatchBeyondClockSkew() throws Exception {
        // Fixed Studio clock: anything after 2026-12-07T15:00:00Z + 5 min
        // of tolerated skew is agent-clock skew.
        final AetherResourceStore<PresenceEvent> eventStore = new InMemoryAetherResourceStore<>();
        final AetherPresenceEventStore skewedStore = new AetherPresenceEventStore(eventStore);
        final ExceptionalResponse<HttpAdapter> started = HttpAdapter.start(new HeedConfig(
                InetAddress.getLoopbackAddress(),
                0,
                WorkingHours.defaults(),
                HeedConfig.DEFAULT_OLLAMA_URL,
                "test-api-key",
                HeedConfig.DEFAULT_IDLE_THRESHOLD,
                HeedConfig.DEFAULT_MAX_CLOCK_SKEW,
                HeedConfig.DEFAULT_INPUT_LULL));
        assertTrue(started.wasNoError());
        final HttpAdapter skewedAdapter = started.response();
        skewedAdapter.createContext("/events", new PresenceEventsEndpoint(skewedStore,
                Clock.fixed(Instant.parse("2026-12-07T15:00:00Z"), ZoneOffset.UTC),
                HeedConfig.DEFAULT_MAX_CLOCK_SKEW,
                new DailySummarizer(new AetherCheckInEntryStore(new InMemoryAetherResourceStore<>()),
                        new AetherMappingRecordStore(new InMemoryAetherResourceStore<>()),
                        new FakeSubTaskCatalog(),
                        new AetherDailySummaryStore(new InMemoryAetherResourceStore<>()),
                        new AetherUnmatchedPostStore(new InMemoryAetherResourceStore<>()),
                        WorkingHours.defaults(),
                        Clock.fixed(Instant.parse("2026-12-07T15:00:00Z"), ZoneOffset.UTC))));
        try {
            // One event beyond now + maxClockSkew rejects the whole batch.
            assertEquals(400, postTo(skewedAdapter, """
                    [
                      {"id": "evt-ok", "type": "active", "timestamp": "2026-12-07T14:58:00Z", "zone": "America/Chicago"},
                      {"id": "evt-skew", "type": "idle", "timestamp": "2026-12-07T15:06:00Z", "zone": "America/Chicago"}
                    ]
                    """, "test-api-key"));
            // Within tolerance: accepted.
            assertEquals(200, postTo(skewedAdapter, """
                    [
                      {"id": "evt-ok", "type": "active", "timestamp": "2026-12-07T15:04:00Z", "zone": "America/Chicago"}
                    ]
                    """, "test-api-key"));

            final ExceptionalResponse<List<PresenceEvent>> all = skewedStore.findAll();
            assertTrue(all.wasNoError());
            assertEquals(1, all.response().size());
            assertEquals("evt-ok", all.response().get(0).id());
        } finally {
            skewedAdapter.close();
        }
    }

    /**
     * The first active event of the day triggers the daily summary job
     * (FR-11): an idle-only batch leaves the job untriggered, while
     * the active batch summarizes the previous day's owed entries.
     * Ingestion succeeds either way.
     *
     * @since 1.0.0
     */
    @Test
    public void firstActiveEventTriggersDailySummarization() throws Exception {
        // Chicago 2026-12-30, the day before the fixed Studio clock's
        // working day: owed for summarization.
        final Instant yesterday = Instant.parse("2026-12-30T20:00:00Z");
        assertTrue(checkInEntries.append(new CheckInEntry("e1", yesterday,
                ZoneId.of("America/Chicago"), "worked",
                yesterday.minus(Duration.ofMinutes(30)), yesterday, List.of(),
                null, true)).wasNoError());

        // An idle-only batch leaves the job untriggered.
        assertEquals(200, post("""
                [{"id": "evt-idle", "type": "idle", "timestamp": "2026-12-30T21:00:00Z", "zone": "America/Chicago"}]
                """, "test-api-key"));
        assertTrue(summaries.findAll().response().isEmpty());

        // The active batch triggers the catch-up: yesterday is
        // watermarked, so the day is no longer owed.
        assertEquals(200, post("""
                [{"id": "evt-active", "type": "active", "timestamp": "2026-12-30T22:00:00Z", "zone": "America/Chicago"}]
                """, "test-api-key"));
        final ExceptionalResponse<List<DailySummary>> watermarks = summaries.findAll();
        assertTrue(watermarks.wasNoError());
        assertEquals(1, watermarks.response().size());
        assertEquals(LocalDate.of(2026, 12, 30), watermarks.response().get(0).day());
    }

    private int post(final String body, final String apiKey) throws Exception {
        return postTo(adapter, body, apiKey);
    }

    private int postTo(final HttpAdapter target, final String body, final String apiKey)
            throws Exception {
        final HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(
                "http://" + target.address().getHostString()
                        + ":" + target.address().getPort() + "/events"))
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (Objects.nonNull(apiKey)) {
            builder.header(ApiKeys.HEADER, apiKey);
        }
        final HttpResponse<Void> response = HttpClient.newHttpClient()
                .send(builder.build(), HttpResponse.BodyHandlers.discarding());
        return response.statusCode();
    }

    private HttpResponse<String> get(final String apiKey) throws Exception {
        final HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(
                "http://" + adapter.address().getHostString()
                        + ":" + adapter.address().getPort() + "/events"))
                .GET();
        if (Objects.nonNull(apiKey)) {
            builder.header(ApiKeys.HEADER, apiKey);
        }
        return HttpClient.newHttpClient()
                .send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
