package org.dempsay.heed;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * A controllable fake OpenAI-compatible chat server for tests, mirroring
 * {@link StubOllama}. It stands in for LiteLLM or another
 * {@code /v1/chat/completions} router being healthy, degraded, slow,
 * unauthorized, or down so prompt phrasing and reply parsing can be
 * exercised without a live model (FR-4, FR-5).
 *
 * <p>A parsing request is recognised by the "JSON object" marker in its
 * instruction; a phrasing request is anything else. Each mode answers a
 * parsing and a phrasing call appropriately. The stub records the last
 * request path, body, and Authorization header so tests can assert the
 * OpenAI request shape and Bearer auth.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
final class StubOpenAi implements AutoCloseable {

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
        SLOW,
        /** Answers with HTTP 401. */
        UNAUTHORIZED,
        /** Answers 200 with blank message content. */
        BLANK,
        /** Answers 200 with a body that is not JSON. */
        MALFORMED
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
    private final AtomicReference<String> lastPath = new AtomicReference<>("");
    private final AtomicReference<String> lastBody = new AtomicReference<>("");
    private final AtomicReference<String> lastAuthorization = new AtomicReference<>();

    private StubOpenAi(final HttpServer server, final String url) {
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
    static StubOpenAi start(final Mode mode) throws IOException {
        final HttpServer server = HttpServer.create(
                new InetSocketAddress("127.0.0.1", 0), 0);
        final StubOpenAi stub = new StubOpenAi(server,
                "http://127.0.0.1:" + server.getAddress().getPort());
        server.createContext("/v1/chat/completions", (final var exchange) -> {
            stub.lastPath.set(exchange.getRequestURI().getPath());
            stub.lastAuthorization.set(exchange.getRequestHeaders()
                    .getFirst("Authorization"));
            final String body = new String(
                    exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            stub.lastBody.set(body);
            if (mode == Mode.SLOW) {
                hold(SLOW_HOLD_MILLIS);
                exchange.close();
                return;
            }
            if (mode == Mode.UNAUTHORIZED) {
                final byte[] reply = "{\"error\":\"unauthorized\"}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(401, reply.length);
                final OutputStream out = exchange.getResponseBody();
                out.write(reply);
                out.close();
                return;
            }
            if (mode == Mode.MALFORMED) {
                final byte[] reply = "not-json".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, reply.length);
                final OutputStream out = exchange.getResponseBody();
                out.write(reply);
                out.close();
                return;
            }
            final byte[] reply = MAPPER.writeValueAsString(Map.of(
                    "choices", List.of(Map.of(
                            "message", Map.of("content", content(mode, body))))))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, reply.length);
            final OutputStream out = exchange.getResponseBody();
            out.write(reply);
            out.close();
        });
        server.start();
        return stub;
    }

    /**
     * Returns a stub whose URL nothing listens on, so every request is
     * refused: the router is down (FR-5).
     *
     * @return a stub pointing at a closed port
     * @throws IOException when an ephemeral port cannot be probed
     * @since 1.0.0
     */
    static StubOpenAi down() throws IOException {
        final HttpServer server = HttpServer.create(
                new InetSocketAddress("127.0.0.1", 0), 0);
        final String url = "http://127.0.0.1:" + server.getAddress().getPort();
        server.stop(0);
        return new StubOpenAi(null, url);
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
     * Returns the path of the last request the stub received.
     *
     * @return the last request path
     * @since 1.0.0
     */
    String lastPath() {
        return lastPath.get();
    }

    /**
     * Returns the body of the last request the stub received.
     *
     * @return the last request body
     * @since 1.0.0
     */
    String lastBody() {
        return lastBody.get();
    }

    /**
     * Returns the Authorization header of the last request, or
     * {@code null} when none was sent.
     *
     * @return the last Authorization header
     * @since 1.0.0
     */
    String lastAuthorization() {
        return lastAuthorization.get();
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
        if (mode == Mode.BLANK) {
            return "";
        }
        final boolean parsing = body.contains("JSON object");
        if (mode == Mode.DEGRADED) {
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
