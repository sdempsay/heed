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
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import org.dempsay.heed.api.MappingRecord;
import org.dempsay.heed.api.PresenceEvent;
import org.dempsay.heed.api.PresenceEventType;
import org.dempsay.heed.api.SubTask;
import org.dempsay.heed.api.WorkingHours;
import org.dempsay.heed.core.config.HeedConfig;
import org.dempsay.heed.core.port.CheckInEntryStore;
import org.dempsay.heed.core.port.MappingRecordStore;
import org.dempsay.heed.core.port.PresenceEventStore;
import org.dempsay.heed.core.port.PromptReplyStore;
import org.dempsay.heed.core.port.SubTaskCatalog;
import org.dempsay.heed.core.service.Scheduler;
import org.dempsay.heed.store.HeedStoreFactory;
import org.dempsay.heed.store.HeedStoreGraph;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link StateEndpoint}: the JSON contract, sub-task
 * catalog listing, and central API-key enforcement (TODO items 7
 * and 19, PRD 5.2, 5.3).
 *
 * <p>The scheduler clock is fixed at Monday 2026-12-07 22:45Z
 * (16:45 Chicago, inside working hours); the seeded active event at
 * 21:00Z leaves 105 minutes of active presence, so the policy is
 * {@code ask}.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class StateEndpointTest {

    private static final ZoneId ZONE = ZoneId.of("America/Chicago");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Timeout keeping the stubbed Ollama calls from ever stalling a test. */
    private static final Duration OLLAMA_TIMEOUT = Duration.ofSeconds(3);

    private PresenceEventStore events;
    private CheckInEntryStore entries;
    private MappingRecordStore mappings;
    private FakeSubTaskCatalog catalog;
    private PromptReplyStore replies;
    private HttpAdapter adapter;
    private StubOllama ollama;

    /**
     * Starts the adapter over fresh in-memory stores with a fixed
     * scheduler clock and a healthy stubbed Ollama.
     *
     * @since 1.0.0
     */
    @Before
    public void setUp() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.HEALTHY);
        final HeedStoreGraph stores = HeedStoreFactory.create(false, null);
        events = stores.presenceEvents();
        entries = stores.entries();
        mappings = stores.mappings();
        catalog = new FakeSubTaskCatalog();
        replies = stores.replies();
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
        adapter.createContext("/state", stateEndpoint(catalog));
    }

    private StateEndpoint stateEndpoint(final SubTaskCatalog jira) {
        return new StateEndpoint(
                events,
                entries,
                mappings,
                jira,
                replies,
                new StateEndpoint.Runtime(
                        new Scheduler(WorkingHours.defaults(), HeedConfig.DEFAULT_INPUT_LULL),
                        Clock.fixed(Instant.parse("2026-12-07T22:45:00Z"), ZoneOffset.UTC),
                        new OllamaClient(ollama.url(), "test-model", OLLAMA_TIMEOUT)));
    }

    /**
     * Stops the adapter and the stubbed Ollama after each test.
     *
     * @since 1.0.0
     */
    @After
    public void tearDown() throws Exception {
        adapter.close();
        ollama.close();
    }

    /**
     * Returns the policy and the open sub-tasks sorted by id.
     *
     * @since 1.0.0
     */
    @Test
    public void returnsPolicyAndSubTasksSortedById() throws Exception {
        appendEvent(PresenceEventType.ACTIVE, "evt-1", "2026-12-07T21:00:00Z");
        // The catalog is the source of truth for the sub-tasks.
        catalog.seed(new SubTask("ST-2", "Second task"));
        catalog.seed(new SubTask("ST-1", "First task"));
        catalog.seed(new SubTask("ST-3", "Third task"));

        final HttpResponse<String> response = get("test-api-key");
        assertEquals(200, response.statusCode());

        final JsonNode body = MAPPER.readTree(response.body());
        assertEquals("ask", body.get("policy").asText());
        // A prompt is due for ask: the phrased prompt rides along.
        assertEquals(StubOllama.PHRASED_PROMPT, body.get("prompt").asText());
        final JsonNode subTasks = body.get("subTasks");
        assertEquals(3, subTasks.size());
        assertEquals("ST-1", subTasks.get(0).get("id").asText());
        assertEquals("First task", subTasks.get(0).get("title").asText());
        assertEquals("ST-2", subTasks.get(1).get("id").asText());
        assertEquals("ST-3", subTasks.get(2).get("id").asText());
    }

    /**
     * The sub-tasks come from the catalog, not from mapping history
     * (TODO item 19): the catalog's id and title ride straight
     * through to the response.
     *
     * @since 1.0.0
     */
    @Test
    public void subTasksComeFromTheCatalog() throws Exception {
        catalog.seed(new SubTask("ST-1", "Current title"));

        final HttpResponse<String> response = get("test-api-key");
        assertEquals(200, response.statusCode());

        final JsonNode body = MAPPER.readTree(response.body());
        final JsonNode subTasks = body.get("subTasks");
        assertEquals(1, subTasks.size());
        assertEquals("ST-1", subTasks.get(0).get("id").asText());
        assertEquals("Current title", subTasks.get(0).get("title").asText());
    }

    /**
     * A configured-but-failing catalog never fails the state poll: with
     * no list read successfully yet, the sub-task field is omitted
     * (TODO item 19 follow-up).
     *
     * @since 1.0.0
     */
    @Test
    public void catalogReadFailureOmitsSubTasks() throws Exception {
        catalog.fail();
        final HttpResponse<String> response = get("test-api-key");
        assertEquals(200, response.statusCode());

        final JsonNode body = MAPPER.readTree(response.body());
        assertEquals(false, body.has("subTasks"));
    }

    /**
     * A configured-but-failing catalog serves the last list read
     * successfully while Jira stays down (TODO item 19 follow-up).
     *
     * @since 1.0.0
     */
    @Test
    public void catalogReadFailureServesLastGood() throws Exception {
        catalog.seed(new SubTask("ST-1", "Current title"));
        // Prime the last-good list with a healthy poll.
        assertEquals(200, get("test-api-key").statusCode());
        catalog.fail();

        final HttpResponse<String> response = get("test-api-key");
        assertEquals(200, response.statusCode());

        final JsonNode body = MAPPER.readTree(response.body());
        final JsonNode subTasks = body.get("subTasks");
        assertEquals(1, subTasks.size());
        assertEquals("ST-1", subTasks.get(0).get("id").asText());
        assertEquals("Current title", subTasks.get(0).get("title").asText());
    }

    /**
     * With Jira unconfigured (a null catalog), the endpoint falls back
     * to the mapping-record history: the latest record per sub-task id
     * wins, sorted by id (TODO item 19 follow-up).
     *
     * @since 1.0.0
     */
    @Test
    public void unconfiguredJiraFallsBackToMappingHistory() throws Exception {
        assertTrue(mappings.append(new MappingRecord("map-1", "entry-1",
                "ST-1", "Old title", Instant.parse("2026-12-07T10:00:00Z")))
                .wasNoError());
        assertTrue(mappings.append(new MappingRecord("map-2", "entry-2",
                "ST-2", "Second task", Instant.parse("2026-12-07T10:30:00Z")))
                .wasNoError());
        assertTrue(mappings.append(new MappingRecord("map-3", "entry-3",
                "ST-1", "Current title", Instant.parse("2026-12-07T11:00:00Z")))
                .wasNoError());
        assertTrue(mappings.append(new MappingRecord("map-0", "entry-0",
                "ST-1", "Stale title", Instant.parse("2026-12-07T09:00:00Z")))
                .wasNoError());
        adapter.createContext("/state-nojira", stateEndpoint(null));

        final HttpResponse<String> response = get("test-api-key", "/state-nojira");
        assertEquals(200, response.statusCode());

        final JsonNode body = MAPPER.readTree(response.body());
        final JsonNode subTasks = body.get("subTasks");
        assertEquals(2, subTasks.size());
        assertEquals("ST-1", subTasks.get(0).get("id").asText());
        assertEquals("Current title", subTasks.get(0).get("title").asText());
        assertEquals("ST-2", subTasks.get(1).get("id").asText());
        assertEquals("Second task", subTasks.get(1).get("title").asText());
    }

    /**
     * Requests without a valid API key are rejected with 401 before the
     * handler runs.
     *
     * @since 1.0.0
     */
    @Test
    public void requiresApiKey() throws Exception {
        assertEquals(401, get(null).statusCode());
        assertEquals(401, get("wrong-key").statusCode());
        assertEquals(200, get("test-api-key").statusCode());
    }

    /**
     * When the policy is away-recovery, the response carries the away
     * window the recovery question covers (FR-2).
     *
     * @since 1.0.0
     */
    @Test
    public void returnsAwayWindowWhenAwayRecovery() throws Exception {
        // Locked at 21:00Z, active return at 21:35Z: a 35-minute away
        // gap with no covering check-in, so recovery is due.
        appendEvent(PresenceEventType.LOCKED, "evt-locked", "2026-12-07T21:00:00Z");
        appendEvent(PresenceEventType.ACTIVE, "evt-return", "2026-12-07T21:35:00Z");

        final HttpResponse<String> response = get("test-api-key");
        assertEquals(200, response.statusCode());

        final JsonNode body = MAPPER.readTree(response.body());
        assertEquals("away-recovery", body.get("policy").asText());
        // A prompt is due for away-recovery: the recovery question is
        // phrased, not suppressed.
        assertEquals(StubOllama.PHRASED_PROMPT, body.get("prompt").asText());
        final JsonNode awayWindow = body.get("awayWindow");
        assertEquals("2026-12-07T21:00:00Z", awayWindow.get("start").asText());
        assertEquals("2026-12-07T21:35:00Z", awayWindow.get("end").asText());
    }

    /**
     * With no observed events the policy is quiet and no prompt is
     * phrased or sent (FR-1).
     *
     * @since 1.0.0
     */
    @Test
    public void omitsPromptWhenQuiet() throws Exception {
        final HttpResponse<String> response = get("test-api-key");
        assertEquals(200, response.statusCode());

        final JsonNode body = MAPPER.readTree(response.body());
        assertEquals("quiet", body.get("policy").asText());
        assertEquals(false, body.has("prompt"));
    }

    /**
     * The away-window field is omitted when the policy is not
     * away-recovery (FR-2).
     *
     * @since 1.0.0
     */
    @Test
    public void omitsAwayWindowWhenNotAwayRecovery() throws Exception {
        appendEvent(PresenceEventType.ACTIVE, "evt-1", "2026-12-07T21:00:00Z");

        final HttpResponse<String> response = get("test-api-key");
        assertEquals(200, response.statusCode());

        final JsonNode body = MAPPER.readTree(response.body());
        assertEquals("ask", body.get("policy").asText());
        assertTrue(body.has("subTasks"));
        assertEquals(false, body.has("awayWindow"));
    }

    private void appendEvent(final PresenceEventType type, final String id,
            final String timestamp) {
        final ExceptionalResponse<PresenceEvent> appended = events.append(new PresenceEvent(
                id, type, Instant.parse(timestamp), ZONE));
        assertTrue(appended.wasNoError());
    }

    private HttpResponse<String> get(final String apiKey) throws Exception {
        return get(apiKey, "/state");
    }

    private HttpResponse<String> get(final String apiKey, final String path)
            throws Exception {
        final HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(
                "http://" + adapter.address().getHostString()
                        + ":" + adapter.address().getPort() + path))
                .GET();
        if (Objects.nonNull(apiKey)) {
            builder.header(ApiKeys.HEADER, apiKey);
        }
        return HttpClient.newHttpClient()
                .send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
