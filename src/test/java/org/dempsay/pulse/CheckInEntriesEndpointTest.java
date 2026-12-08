package org.dempsay.pulse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.aether.store.memory.InMemoryAetherResourceStore;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link CheckInEntriesEndpoint}: split entries, entries
 * without a sub-task mapping, correction append, id dedup, the
 * derived-elapsed contract (TODO item 6, FR-3, FR-6, FR-11, FR-12,
 * FR-14), and the Ollama parse flag (TODO item 9, FR-4, FR-5).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class CheckInEntriesEndpointTest {

    private static final ZoneId ZONE = ZoneId.of("America/Chicago");

    /** Timeout keeping the stubbed Ollama calls from ever stalling a test. */
    private static final Duration OLLAMA_TIMEOUT = Duration.ofSeconds(3);

    private AetherCheckInEntryStore store;
    private HttpAdapter adapter;
    private StubOllama ollama;

    /** Adapters and stubs a test created beyond the shared ones. */
    private final List<AutoCloseable> extras = new ArrayList<>();

    /**
     * Starts the adapter over a fresh in-memory entry store with a
     * healthy stubbed Ollama.
     *
     * @since 1.0.0
     */
    @Before
    public void setUp() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.HEALTHY);
        final AetherResourceStore<CheckInEntry> entryStore = new InMemoryAetherResourceStore<>();
        store = new AetherCheckInEntryStore(entryStore);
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
        adapter.createContext("/entries", new CheckInEntriesEndpoint(store,
                Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC),
                HeedConfig.DEFAULT_MAX_CLOCK_SKEW,
                new OllamaClient(ollama.url(), "test-model", OLLAMA_TIMEOUT)));
    }

    /**
     * Stops the adapter and every stub after each test.
     *
     * @since 1.0.0
     */
    @After
    public void tearDown() throws Exception {
        adapter.close();
        ollama.close();
        for (final AutoCloseable extra : extras) {
            extra.close();
        }
    }

    /**
     * Accepts an entry carrying multiple sub-task splits; the stored
     * entry round-trips through the port and its elapsed derives from
     * the presence window (FR-3, FR-14).
     *
     * @since 1.0.0
     */
    @Test
    public void acceptsEntryWithSplits() throws Exception {
        final String entry = """
                {
                  "id": "entry-1",
                  "timestamp": "2026-12-07T14:45:00Z",
                  "zone": "America/Chicago",
                  "notes": "split across focus and reviews",
                  "windowStart": "2026-12-07T14:00:00Z",
                  "windowEnd": "2026-12-07T14:45:00Z",
                  "splits": [
                    {"subTaskId": "st-1", "minutes": 30},
                    {"subTaskId": "st-2", "minutes": 15}
                  ]
                }
                """;

        assertEquals(200, post(entry, "test-api-key"));

        final ExceptionalResponse<List<CheckInEntry>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(1, all.response().size());
        final CheckInEntry stored = all.response().get(0);
        assertEquals("entry-1", stored.id());
        assertEquals(Instant.parse("2026-12-07T14:45:00Z"), stored.timestamp());
        assertEquals(ZONE, stored.zone());
        assertEquals("split across focus and reviews", stored.notes());
        assertEquals(Instant.parse("2026-12-07T14:00:00Z"), stored.windowStart());
        assertEquals(Instant.parse("2026-12-07T14:45:00Z"), stored.windowEnd());
        assertEquals(List.of(
                new SubTaskSplit("st-1", Duration.ofMinutes(30)),
                new SubTaskSplit("st-2", Duration.ofMinutes(15))), stored.splits());
        assertNull(stored.correctsId());
        // Elapsed is derived from the window, never supplied by the user.
        assertEquals(Duration.ofMinutes(45),
                Duration.between(stored.windowStart(), stored.windowEnd()));
    }

    /**
     * Accepts an entry with no sub-task mapping: the splits list is
     * empty and the entry is stored like any other (FR-11).
     *
     * @since 1.0.0
     */
    @Test
    public void acceptsEntryWithoutSplits() throws Exception {
        final String entry = """
                {
                  "id": "entry-1",
                  "timestamp": "2026-12-07T14:45:00Z",
                  "zone": "America/Chicago",
                  "notes": "no mapping yet",
                  "windowStart": "2026-12-07T14:00:00Z",
                  "windowEnd": "2026-12-07T14:45:00Z"
                }
                """;

        assertEquals(200, post(entry, "test-api-key"));

        final ExceptionalResponse<List<CheckInEntry>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(1, all.response().size());
        assertTrue(all.response().get(0).splits().isEmpty());
    }

    /**
     * A correction appends a new entry referencing the original id;
     * the original is untouched (FR-6).
     *
     * @since 1.0.0
     */
    @Test
    public void correctionAppendsNewEntryReferencingOriginal() throws Exception {
        assertEquals(200, post("""
                {
                  "id": "entry-1",
                  "timestamp": "2026-12-07T14:45:00Z",
                  "zone": "America/Chicago",
                  "notes": "wrong task attribution",
                  "windowStart": "2026-12-07T14:00:00Z",
                  "windowEnd": "2026-12-07T14:45:00Z",
                  "splits": [{"subTaskId": "st-1", "minutes": 45}]
                }
                """, "test-api-key"));

        assertEquals(200, post("""
                {
                  "id": "entry-2",
                  "timestamp": "2026-12-07T15:10:00Z",
                  "zone": "America/Chicago",
                  "notes": "actually st-2 all window",
                  "windowStart": "2026-12-07T14:00:00Z",
                  "windowEnd": "2026-12-07T14:45:00Z",
                  "splits": [{"subTaskId": "st-2", "minutes": 45}],
                  "correctsId": "entry-1"
                }
                """, "test-api-key"));

        final ExceptionalResponse<List<CheckInEntry>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(2, all.response().size());
        // Append order is preserved; the original still says st-1.
        assertEquals("entry-1", all.response().get(0).id());
        assertEquals(List.of(new SubTaskSplit("st-1", Duration.ofMinutes(45))),
                all.response().get(0).splits());
        assertNull(all.response().get(0).correctsId());
        assertEquals("entry-2", all.response().get(1).id());
        assertEquals("entry-1", all.response().get(1).correctsId());
    }

    /**
     * Replaying the same entry is a silent no-op: ids already stored
     * are not appended again, so offline flushes never double-count
     * (FR-12).
     *
     * @since 1.0.0
     */
    @Test
    public void replayingSameEntryTwiceIsDeduplicated() throws Exception {
        final String entry = """
                {
                  "id": "entry-1",
                  "timestamp": "2026-12-07T14:45:00Z",
                  "zone": "America/Chicago",
                  "notes": "morning focus",
                  "windowStart": "2026-12-07T14:00:00Z",
                  "windowEnd": "2026-12-07T14:45:00Z"
                }
                """;

        assertEquals(200, post(entry, "test-api-key"));
        assertEquals(200, post(entry, "test-api-key"));

        final ExceptionalResponse<List<CheckInEntry>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(1, all.response().size());
    }

    /**
     * Requests without a valid API key are rejected with 401 before the
     * handler runs.
     *
     * @since 1.0.0
     */
    @Test
    public void requiresApiKey() throws Exception {
        final String entry = """
                {
                  "id": "entry-1",
                  "timestamp": "2026-12-07T14:45:00Z",
                  "zone": "America/Chicago",
                  "notes": "morning focus",
                  "windowStart": "2026-12-07T14:00:00Z",
                  "windowEnd": "2026-12-07T14:45:00Z"
                }
                """;

        assertEquals(401, post(entry, null));
        assertEquals(401, post(entry, "wrong-key"));
        assertEquals(200, post(entry, "test-api-key"));

        final ExceptionalResponse<List<CheckInEntry>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(1, all.response().size());
    }

    /**
     * A body that fails to parse or validate is rejected with 400 and
     * nothing is stored — including a user-supplied elapsed field, which
     * the wire shape does not accept (FR-3).
     *
     * @since 1.0.0
     */
    @Test
    public void rejectsMalformedEntry() throws Exception {
        assertEquals(400, post("not json", "test-api-key"));
        assertEquals(400, post("""
                {
                  "id": "entry-1",
                  "timestamp": "yesterday-ish",
                  "zone": "America/Chicago",
                  "notes": "bad timestamp",
                  "windowStart": "2026-12-07T14:00:00Z",
                  "windowEnd": "2026-12-07T14:45:00Z"
                }
                """, "test-api-key"));
        // Elapsed must derive from the window, never come from the wire.
        assertEquals(400, post("""
                {
                  "id": "entry-1",
                  "timestamp": "2026-12-07T14:45:00Z",
                  "zone": "America/Chicago",
                  "notes": "user-supplied elapsed",
                  "windowStart": "2026-12-07T14:00:00Z",
                  "windowEnd": "2026-12-07T14:45:00Z",
                  "elapsedMinutes": 45
                }
                """, "test-api-key"));
        assertEquals(400, post("""
                {
                  "id": "entry-1",
                  "timestamp": "2026-12-07T14:45:00Z",
                  "zone": "America/Chicago",
                  "notes": "negative split",
                  "windowStart": "2026-12-07T14:00:00Z",
                  "windowEnd": "2026-12-07T14:45:00Z",
                  "splits": [{"subTaskId": "st-1", "minutes": -5}]
                }
                """, "test-api-key"));
        assertEquals(400, post("""
                {
                  "id": "entry-1",
                  "timestamp": "2026-12-07T14:45:00Z",
                  "zone": "America/Chicago",
                  "notes": "window ends before it starts",
                  "windowStart": "2026-12-07T15:00:00Z",
                  "windowEnd": "2026-12-07T14:45:00Z"
                }
                """, "test-api-key"));

        final ExceptionalResponse<List<CheckInEntry>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertTrue(all.response().isEmpty());
    }

    /**
     * An entry future-dated beyond the tolerated clock skew is rejected
     * with 400 and nothing is stored (PRD 5.3).
     *
     * @since 1.0.0
     */
    @Test
    public void rejectsEntryBeyondClockSkew() throws Exception {
        // Fixed Studio clock: anything after 2026-12-07T15:00:00Z + 5 min
        // of tolerated skew is agent-clock skew.
        final AetherResourceStore<CheckInEntry> entryStore = new InMemoryAetherResourceStore<>();
        final AetherCheckInEntryStore skewedStore = new AetherCheckInEntryStore(entryStore);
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
        skewedAdapter.createContext("/entries", new CheckInEntriesEndpoint(skewedStore,
                Clock.fixed(Instant.parse("2026-12-07T15:00:00Z"), ZoneOffset.UTC),
                HeedConfig.DEFAULT_MAX_CLOCK_SKEW,
                new OllamaClient(ollama.url(), "test-model", OLLAMA_TIMEOUT)));
        try {
            // windowEnd beyond now + maxClockSkew.
            assertEquals(400, postTo(skewedAdapter, """
                    {
                      "id": "entry-skew",
                      "timestamp": "2026-12-07T15:02:00Z",
                      "zone": "America/Chicago",
                      "notes": "agent clock ahead",
                      "windowStart": "2026-12-07T14:30:00Z",
                      "windowEnd": "2026-12-07T15:06:00Z"
                    }
                    """, "test-api-key"));
            // timestamp beyond now + maxClockSkew.
            assertEquals(400, postTo(skewedAdapter, """
                    {
                      "id": "entry-skew-2",
                      "timestamp": "2026-12-07T15:06:00Z",
                      "zone": "America/Chicago",
                      "notes": "agent clock ahead",
                      "windowStart": "2026-12-07T14:30:00Z",
                      "windowEnd": "2026-12-07T15:00:00Z"
                    }
                    """, "test-api-key"));
            // Within tolerance: accepted.
            assertEquals(200, postTo(skewedAdapter, """
                    {
                      "id": "entry-ok",
                      "timestamp": "2026-12-07T15:04:00Z",
                      "zone": "America/Chicago",
                      "notes": "within tolerance",
                      "windowStart": "2026-12-07T14:30:00Z",
                      "windowEnd": "2026-12-07T15:04:00Z"
                    }
                    """, "test-api-key"));

            final ExceptionalResponse<List<CheckInEntry>> all = skewedStore.findAll();
            assertTrue(all.wasNoError());
            assertEquals(1, all.response().size());
            assertEquals("entry-ok", all.response().get(0).id());
        } finally {
            skewedAdapter.close();
        }
    }

    /**
     * A healthy Ollama whose reply is a JSON object stores the entry
     * parsed (FR-4).
     *
     * @since 1.0.0
     */
    @Test
    public void healthyOllamaStoresEntryParsed() throws Exception {
        assertEquals(200, post(entryJson("entry-parsed", "morning focus"), "test-api-key"));

        final ExceptionalResponse<List<CheckInEntry>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(1, all.response().size());
        assertEquals("morning focus", all.response().get(0).notes());
        assertTrue(all.response().get(0).parsed());
    }

    /**
     * A degraded Ollama whose reply is not a JSON object stores the raw
     * text with parsed false, never dropping the entry (FR-4).
     *
     * @since 1.0.0
     */
    @Test
    public void degradedOllamaStoresEntryUnparsed() throws Exception {
        final StubOllama degraded = StubOllama.start(StubOllama.Mode.DEGRADED);
        extras.add(degraded);
        final HttpAdapter degradedAdapter = adapterOver(
                new OllamaClient(degraded.url(), "test-model", OLLAMA_TIMEOUT));
        extras.add(degradedAdapter);

        assertEquals(200, postTo(degradedAdapter,
                entryJson("entry-degraded", "chatty reply"), "test-api-key"));

        final ExceptionalResponse<List<CheckInEntry>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(1, all.response().size());
        assertEquals("chatty reply", all.response().get(0).notes());
        assertEquals(false, all.response().get(0).parsed());
    }

    /**
     * A down Ollama still accepts the entry: the raw text is stored
     * with parsed false for the re-parse sweep (FR-4, FR-5).
     *
     * @since 1.0.0
     */
    @Test
    public void downOllamaStillAcceptsEntryUnparsed() throws Exception {
        final StubOllama down = StubOllama.down();
        final HttpAdapter downAdapter = adapterOver(
                new OllamaClient(down.url(), "test-model", OLLAMA_TIMEOUT));
        extras.add(downAdapter);

        assertEquals(200, postTo(downAdapter,
                entryJson("entry-down", "offline answer"), "test-api-key"));

        final ExceptionalResponse<List<CheckInEntry>> all = store.findAll();
        assertTrue(all.wasNoError());
        assertEquals(1, all.response().size());
        assertEquals("offline answer", all.response().get(0).notes());
        assertEquals(false, all.response().get(0).parsed());
    }

    private HttpAdapter adapterOver(final OllamaClient ollamaClient) {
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
        final HttpAdapter target = started.response();
        target.createContext("/entries", new CheckInEntriesEndpoint(store,
                Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneOffset.UTC),
                HeedConfig.DEFAULT_MAX_CLOCK_SKEW, ollamaClient));
        return target;
    }

    private static String entryJson(final String id, final String notes) {
        return """
                {
                  "id": "%s",
                  "timestamp": "2026-12-07T14:45:00Z",
                  "zone": "America/Chicago",
                  "notes": "%s",
                  "windowStart": "2026-12-07T14:00:00Z",
                  "windowEnd": "2026-12-07T14:45:00Z"
                }
                """.formatted(id, notes);
    }

    private int post(final String body, final String apiKey) throws Exception {
        return postTo(adapter, body, apiKey);
    }

    private int postTo(final HttpAdapter target, final String body, final String apiKey)
            throws Exception {
        final HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(
                "http://" + target.address().getHostString()
                        + ":" + target.address().getPort() + "/entries"))
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (Objects.nonNull(apiKey)) {
            builder.header(ApiKeys.HEADER, apiKey);
        }
        final HttpResponse<Void> response = HttpClient.newHttpClient()
                .send(builder.build(), HttpResponse.BodyHandlers.discarding());
        return response.statusCode();
    }
}
