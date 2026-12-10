package org.dempsay.heed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import org.junit.After;
import org.junit.Test;

import org.dempsay.heed.api.PresenceWindow;
import org.dempsay.heed.api.PromptPolicy;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link OllamaClient} against a stubbed Ollama that is
 * healthy, degraded, slow, or down (TODO item 9, PRD 5.2, FR-4, FR-5).
 *
 * <p>Phrasing never fails: every mode yields a prompt, canned when the
 * model is down, slow, or degraded. Parsing succeeds only on a healthy
 * model returning a JSON object; the other modes fail so the caller
 * stores the raw text with parsed false.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class OllamaClientTest {

    /** Timeout for stubs that answer or refuse promptly. */
    private static final Duration TIMELY_TIMEOUT = Duration.ofSeconds(1);

    /** Timeout shorter than the slow stub's hold, so the client gives up. */
    private static final Duration IMPATIENT_TIMEOUT = Duration.ofMillis(200);

    private StubOllama ollama;

    /**
     * Stops the stub after each test.
     *
     * @since 1.0.0
     */
    @After
    public void tearDown() {
        if (Objects.nonNull(ollama)) {
            ollama.close();
        }
    }

    /**
     * A healthy model phrases the prompt.
     *
     * @since 1.0.0
     */
    @Test
    public void phrasesPromptWhenHealthy() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.HEALTHY);
        final ExceptionalResponse<String> phrased = client(TIMELY_TIMEOUT)
                .phrasePrompt(PromptPolicy.ASK, List.of("ST-1"), null);
        assertTrue(phrased.wasNoError());
        assertEquals(StubOllama.PHRASED_PROMPT, phrased.response());
    }

    /**
     * A down model falls back to the canned prompt; the prompt is never
     * suppressed (FR-5).
     *
     * @since 1.0.0
     */
    @Test
    public void cannedPromptWhenOllamaDown() throws Exception {
        ollama = StubOllama.down();
        final ExceptionalResponse<String> phrased = client(TIMELY_TIMEOUT)
                .phrasePrompt(PromptPolicy.ASK, List.of(), null);
        assertTrue(phrased.wasNoError());
        assertEquals("Check-in time: what have you been working on?",
                phrased.response());
    }

    /**
     * A slow model falls back to the canned prompt within the client
     * timeout; a slow model never delays a prompt (PRD 5.2).
     *
     * @since 1.0.0
     */
    @Test
    public void cannedPromptWhenOllamaSlow() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.SLOW);
        final ExceptionalResponse<String> phrased = client(IMPATIENT_TIMEOUT)
                .phrasePrompt(PromptPolicy.ASK, List.of(), null);
        assertTrue(phrased.wasNoError());
        assertEquals("Check-in time: what have you been working on?",
                phrased.response());
    }

    /**
     * A degraded model whose reply carries no usable content falls back
     * to the canned prompt.
     *
     * @since 1.0.0
     */
    @Test
    public void cannedPromptWhenOllamaDegraded() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.DEGRADED);
        final ExceptionalResponse<String> phrased = client(TIMELY_TIMEOUT)
                .phrasePrompt(PromptPolicy.ASK, List.of(), null);
        assertTrue(phrased.wasNoError());
        assertEquals("Check-in time: what have you been working on?",
                phrased.response());
    }

    /**
     * The canned away-recovery prompt covers the away window.
     *
     * @since 1.0.0
     */
    @Test
    public void cannedAwayRecoveryPromptCoversAwayWindow() throws Exception {
        ollama = StubOllama.down();
        final PresenceWindow window = new PresenceWindow(
                Instant.parse("2026-12-07T21:00:00Z"),
                Instant.parse("2026-12-07T21:35:00Z"));
        final ExceptionalResponse<String> phrased = client(TIMELY_TIMEOUT)
                .phrasePrompt(PromptPolicy.AWAY_RECOVERY, List.of(), window);
        assertTrue(phrased.wasNoError());
        assertTrue(phrased.response().contains(window.start().toString()));
        assertTrue(phrased.response().contains(window.end().toString()));
    }

    /**
     * A healthy model whose reply is a JSON object parses the reply.
     *
     * @since 1.0.0
     */
    @Test
    public void parsesReplyWhenHealthy() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.HEALTHY);
        final ExceptionalResponse<String> parsed = client(TIMELY_TIMEOUT)
                .parseReply("30 minutes on ST-1");
        assertTrue(parsed.wasNoError());
        assertEquals(StubOllama.PARSED_RECORD, parsed.response());
    }

    /**
     * A down model fails the parse so the caller stores the raw text
     * with parsed false (FR-4, FR-5).
     *
     * @since 1.0.0
     */
    @Test
    public void parseFailsWhenOllamaDown() throws Exception {
        ollama = StubOllama.down();
        assertTrue(client(TIMELY_TIMEOUT).parseReply("30 minutes on ST-1").wasError());
    }

    /**
     * A slow model fails the parse within the client timeout so the
     * caller stores the raw text with parsed false (FR-4).
     *
     * @since 1.0.0
     */
    @Test
    public void parseFailsWhenOllamaSlow() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.SLOW);
        assertTrue(client(IMPATIENT_TIMEOUT).parseReply("30 minutes on ST-1").wasError());
    }

    /**
     * A degraded model whose reply is not a JSON object fails the parse
     * so the caller stores the raw text with parsed false (FR-4).
     *
     * @since 1.0.0
     */
    @Test
    public void parseFailsWhenOllamaDegraded() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.DEGRADED);
        assertTrue(client(TIMELY_TIMEOUT).parseReply("30 minutes on ST-1").wasError());
    }

    private OllamaClient client(final Duration timeout) {
        return new OllamaClient(ollama.url(), "test-model", timeout);
    }
}