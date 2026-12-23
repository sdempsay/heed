package org.dempsay.heed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.After;
import org.junit.Test;

import org.dempsay.heed.api.PromptPolicy;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link OllamaClient} against a stubbed OpenAI-compatible
 * {@code /v1/chat/completions} endpoint that is healthy, degraded,
 * slow, unauthorized, or down (PRD 5.2, FR-4, FR-5).
 *
 * <p>Phrasing never fails: every mode yields a prompt, canned when the
 * model is down, slow, or degraded. Parsing succeeds only on a healthy
 * model returning a JSON object; the other modes fail so the caller
 * stores the raw text with parsed false.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class OllamaClientOpenAiTest {

    /** Timeout for stubs that answer or refuse promptly. */
    private static final Duration TIMELY_TIMEOUT = Duration.ofSeconds(1);

    /** Timeout shorter than the slow stub's hold, so the client gives up. */
    private static final Duration IMPATIENT_TIMEOUT = Duration.ofMillis(200);

    private static final String API_KEY = "test-llm-key";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private StubOpenAi openai;

    /**
     * Stops the stub after each test.
     *
     * @since 1.0.0
     */
    @After
    public void tearDown() {
        if (Objects.nonNull(openai)) {
            openai.close();
        }
    }

    /**
     * A healthy OpenAI-compatible model phrases the prompt and the
     * client posts the chat-completions request shape.
     *
     * @since 1.0.0
     */
    @Test
    public void phrasesPromptWhenHealthy() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.HEALTHY);
        final ExceptionalResponse<String> phrased = client(TIMELY_TIMEOUT)
                .phrasePrompt(PromptPolicy.ASK, List.of("ST-1"), null);
        assertTrue(phrased.wasNoError());
        assertEquals(StubOpenAi.PHRASED_PROMPT, phrased.response());
        assertEquals("/v1/chat/completions", openai.lastPath());
        final JsonNode request = MAPPER.readTree(openai.lastBody());
        assertEquals("test-model", request.path("model").asText());
        assertEquals("user", request.path("messages").path(0).path("role").asText());
        assertTrue(request.path("messages").path(0).path("content").asText()
                .contains("Policy: ask"));
        assertFalse(request.path("stream").asBoolean());
    }

    /**
     * A configured API key is sent as {@code Authorization: Bearer}.
     *
     * @since 1.0.0
     */
    @Test
    public void sendsBearerAuthorizationWhenKeyConfigured() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.HEALTHY);
        client(TIMELY_TIMEOUT).phrasePrompt(PromptPolicy.ASK, List.of(), null);
        assertEquals("Bearer " + API_KEY, openai.lastAuthorization());
    }

    /**
     * No Authorization header is sent when no API key is configured.
     *
     * @since 1.0.0
     */
    @Test
    public void omitsAuthorizationWhenKeyBlank() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.HEALTHY);
        new OllamaClient(openai.url(), "test-model", TIMELY_TIMEOUT,
                OllamaClient.ApiStyle.OPENAI, "")
                .phrasePrompt(PromptPolicy.ASK, List.of(), null);
        assertNull(openai.lastAuthorization());
    }

    /**
     * A URL ending in {@code /v1} still posts to
     * {@code /v1/chat/completions}.
     *
     * @since 1.0.0
     */
    @Test
    public void appendsCompletionsPathWhenBaseEndsWithV1() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.HEALTHY);
        new OllamaClient(openai.url() + "/v1", "test-model", TIMELY_TIMEOUT,
                OllamaClient.ApiStyle.OPENAI, API_KEY)
                .phrasePrompt(PromptPolicy.ASK, List.of(), null);
        assertEquals("/v1/chat/completions", openai.lastPath());
    }

    /**
     * A down router falls back to the canned prompt; the prompt is never
     * suppressed (FR-5).
     *
     * @since 1.0.0
     */
    @Test
    public void cannedPromptWhenRouterDown() throws Exception {
        openai = StubOpenAi.down();
        final ExceptionalResponse<String> phrased = client(TIMELY_TIMEOUT)
                .phrasePrompt(PromptPolicy.ASK, List.of(), null);
        assertTrue(phrased.wasNoError());
        assertEquals("Check-in time: what have you been working on?",
                phrased.response());
    }

    /**
     * A slow router falls back to the canned prompt within the client
     * timeout; a slow model never delays a prompt (PRD 5.2).
     *
     * @since 1.0.0
     */
    @Test
    public void cannedPromptWhenRouterSlow() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.SLOW);
        final ExceptionalResponse<String> phrased = client(IMPATIENT_TIMEOUT)
                .phrasePrompt(PromptPolicy.ASK, List.of(), null);
        assertTrue(phrased.wasNoError());
        assertEquals("Check-in time: what have you been working on?",
                phrased.response());
    }

    /**
     * A degraded router whose reply carries no usable content falls back
     * to the canned prompt.
     *
     * @since 1.0.0
     */
    @Test
    public void cannedPromptWhenRouterDegraded() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.DEGRADED);
        final ExceptionalResponse<String> phrased = client(TIMELY_TIMEOUT)
                .phrasePrompt(PromptPolicy.ASK, List.of(), null);
        assertTrue(phrased.wasNoError());
        assertEquals("Check-in time: what have you been working on?",
                phrased.response());
    }

    /**
     * A non-200 status falls back to the canned prompt.
     *
     * @since 1.0.0
     */
    @Test
    public void cannedPromptWhenRouterUnauthorized() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.UNAUTHORIZED);
        final ExceptionalResponse<String> phrased = client(TIMELY_TIMEOUT)
                .phrasePrompt(PromptPolicy.ASK, List.of(), null);
        assertTrue(phrased.wasNoError());
        assertEquals("Check-in time: what have you been working on?",
                phrased.response());
    }

    /**
     * Blank {@code choices[0].message.content} falls back to the canned
     * prompt.
     *
     * @since 1.0.0
     */
    @Test
    public void cannedPromptWhenContentBlank() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.BLANK);
        final ExceptionalResponse<String> phrased = client(TIMELY_TIMEOUT)
                .phrasePrompt(PromptPolicy.ASK, List.of(), null);
        assertTrue(phrased.wasNoError());
        assertEquals("Check-in time: what have you been working on?",
                phrased.response());
    }

    /**
     * A healthy model whose reply is a JSON object parses the reply from
     * {@code choices[0].message.content}.
     *
     * @since 1.0.0
     */
    @Test
    public void parsesReplyWhenHealthy() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.HEALTHY);
        final ExceptionalResponse<String> parsed = client(TIMELY_TIMEOUT)
                .parseReply("30 minutes on ST-1");
        assertTrue(parsed.wasNoError());
        assertEquals(StubOpenAi.PARSED_RECORD, parsed.response());
    }

    /**
     * A down router fails the parse so the caller stores the raw text
     * with parsed false (FR-4, FR-5).
     *
     * @since 1.0.0
     */
    @Test
    public void parseFailsWhenRouterDown() throws Exception {
        openai = StubOpenAi.down();
        assertTrue(client(TIMELY_TIMEOUT).parseReply("30 minutes on ST-1").wasError());
    }

    /**
     * A slow router fails the parse within the client timeout so the
     * caller stores the raw text with parsed false (FR-4).
     *
     * @since 1.0.0
     */
    @Test
    public void parseFailsWhenRouterSlow() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.SLOW);
        assertTrue(client(IMPATIENT_TIMEOUT).parseReply("30 minutes on ST-1").wasError());
    }

    /**
     * A degraded router whose reply is not a JSON object fails the parse
     * so the caller stores the raw text with parsed false (FR-4).
     *
     * @since 1.0.0
     */
    @Test
    public void parseFailsWhenRouterDegraded() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.DEGRADED);
        assertTrue(client(TIMELY_TIMEOUT).parseReply("30 minutes on ST-1").wasError());
    }

    /**
     * A non-200 status fails the parse so the caller stores the raw
     * text with parsed false (FR-4).
     *
     * @since 1.0.0
     */
    @Test
    public void parseFailsWhenRouterUnauthorized() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.UNAUTHORIZED);
        assertTrue(client(TIMELY_TIMEOUT).parseReply("30 minutes on ST-1").wasError());
    }

    /**
     * Blank content fails the parse so the caller stores the raw text
     * with parsed false (FR-4).
     *
     * @since 1.0.0
     */
    @Test
    public void parseFailsWhenContentBlank() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.BLANK);
        assertTrue(client(TIMELY_TIMEOUT).parseReply("30 minutes on ST-1").wasError());
    }

    /**
     * A malformed 200 body fails the parse so the caller stores the raw
     * text with parsed false (FR-4).
     *
     * @since 1.0.0
     */
    @Test
    public void parseFailsWhenBodyMalformed() throws Exception {
        openai = StubOpenAi.start(StubOpenAi.Mode.MALFORMED);
        assertTrue(client(TIMELY_TIMEOUT).parseReply("30 minutes on ST-1").wasError());
    }

    /**
     * URL detection selects OpenAI-compatible mode when the base URL
     * already names {@code /v1}.
     *
     * @since 1.0.0
     */
    @Test
    public void detectsOpenAiFromV1Url() {
        assertEquals(OllamaClient.ApiStyle.OPENAI,
                OllamaClient.resolveApiStyle("", "http://llm-router:4000/v1"));
        assertEquals(OllamaClient.ApiStyle.OLLAMA,
                OllamaClient.resolveApiStyle("", "http://host.docker.internal:11434"));
        assertEquals(OllamaClient.ApiStyle.OPENAI,
                OllamaClient.resolveApiStyle("litellm", "http://llm-router:4000"));
        assertEquals(OllamaClient.ApiStyle.OLLAMA,
                OllamaClient.resolveApiStyle("ollama", "http://llm-router:4000/v1"));
        assertThrows(IllegalArgumentException.class,
                () -> OllamaClient.resolveApiStyle("anthropic",
                        "http://llm-router:4000"));
    }

    private OllamaClient client(final Duration timeout) {
        return new OllamaClient(openai.url(), "test-model", timeout,
                OllamaClient.ApiStyle.OPENAI, API_KEY);
    }
}
