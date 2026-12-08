package org.dempsay.pulse;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * A controllable fake Ollama chat server for tests, mirroring the JDK
 * {@link HttpServer} pattern used by {@link HttpAdapter}. It stands in
 * for Ollama being healthy, degraded, slow, or down so prompt phrasing
 * and reply parsing can be exercised without a live model (FR-4, FR-5).
 *
 * <p>A parsing request is recognised by the "JSON object" marker in its
 * instruction; a phrasing request is anything else. Each mode answers a
 * parsing and a phrasing call appropriately: healthy returns a usable
 * reply, degraded returns an unusable one, slow holds the reply past any
 * client timeout, and down is a URL nothing listens on.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
final class StubOllama implements AutoCloseable {

    /**
     * How the stub answers a request.
     *
     * @since 1.0.0
     */
    enum Mode {
        /** Answers promptly with a usable reply. */
        HEALTHY,
        /** Answers promptly with an unusable reply. */
        DEGRADED,
        /** Holds the reply past any sane client timeout. */
        SLOW
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Structured record a healthy parse returns. */
    static final String PARSED_RECORD = "{\"task\":\"st-1\",\"minutes\":30}";

    /** Prompt a healthy phrasing returns. */
    static final String PHRASED_PROMPT = "What have you been working on?";

    /** Prose a degraded parse returns; it is not JSON. */
    private static final String DEGRADED_REPLY = "Sure! Here is a chatty reply, no JSON.";

    /** Millis a slow mode holds before giving up on answering. */
    private static final long SLOW_HOLD_MILLIS = 600;

    private final HttpServer server;
    private final String url;

    private StubOllama(final HttpServer server, final String url) {
        this.server = server;
        this.url = url;
    }

    /**
     * Starts a stub answering per the given mode on an ephemeral port.
     *
     * @param mode how the stub answers
     * @return the running stub
     * @throws IOException when the server cannot bind
     * @since 1.0.0
     */
    static StubOllama start(final Mode mode) throws IOException {
        final HttpServer server = HttpServer.create(
                new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", (final var exchange) -> {
            final String body = new String(
                    exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (mode == Mode.SLOW) {
                hold(SLOW_HOLD_MILLIS);
                exchange.close();
                return;
            }
            final byte[] reply = MAPPER.writeValueAsString(Map.of(
                    "message", Map.of("content", content(mode, body)))).getBytes(
                            StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, reply.length);
            final OutputStream out = exchange.getResponseBody();
            out.write(reply);
            out.close();
        });
        server.start();
        return new StubOllama(server,
                "http://127.0.0.1:" + server.getAddress().getPort());
    }

    /**
     * Returns a stub whose URL nothing listens on, so every request is
     * refused: Ollama is down (FR-5).
     *
     * @return a stub pointing at a closed port
     * @throws IOException when an ephemeral port cannot be probed
     * @since 1.0.0
     */
    static StubOllama down() throws IOException {
        final HttpServer server = HttpServer.create(
                new InetSocketAddress("127.0.0.1", 0), 0);
        final String url = "http://127.0.0.1:" + server.getAddress().getPort();
        server.stop(0);
        return new StubOllama(null, url);
    }

    /**
     * Returns the base URL to point an {@link OllamaClient} at.
     *
     * @return the stub base URL
     * @since 1.0.0
     */
    String url() {
        return url;
    }

    /**
     * Stops the stub and releases its listening socket.
     *
     * @since 1.0.0
     */
    @Override
    public void close() {
        if (Objects.nonNull(server)) {
            server.stop(0);
        }
    }

    private static String content(final Mode mode, final String body) {
        final boolean parsing = body.contains("JSON object");
        if (mode == Mode.DEGRADED) {
            // Unusable either way: prose the parser cannot read, or an
            // empty reply the phraser cannot use.
            return parsing ? DEGRADED_REPLY : "";
        }
        return parsing ? PARSED_RECORD : PHRASED_PROMPT;
    }

    private static void hold(final long millis) {
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        long remaining = deadline - System.nanoTime();
        while (remaining > 0) {
            LockSupport.parkNanos(remaining);
            remaining = deadline - System.nanoTime();
        }
    }
}