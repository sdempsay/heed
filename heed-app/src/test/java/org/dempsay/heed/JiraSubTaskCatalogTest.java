package org.dempsay.heed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;

import org.junit.Test;

import org.dempsay.heed.api.SubTask;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link JiraSubTaskCatalog} against a local stub standing
 * in for Jira (TODO item 19): the client parses the open SP sub-tasks
 * from a search/jql reply, fails its response on a non-200, and every
 * call is a GET of the current search endpoint — no Jira is reachable
 * by these tests.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class JiraSubTaskCatalogTest {

    // The search/jql reply shape: issues plus the paging markers that
    // replaced startAt/total (the deprecated /search was removed on
    // Jira Cloud, CHANGE-2046).
    private static final String SEARCH_REPLY = """
            {"issues": [
              {"key": "SP-2", "fields": {"summary": "Second task"}},
              {"key": "SP-1", "fields": {"summary": "First task"}}
            ], "nextPageToken": null, "isLast": true}
            """;

    /**
     * A healthy search reply parses into the catalog's sub-tasks, and
     * the call is a GET of the search/jql endpoint carrying Basic
     * credentials.
     *
     * @throws Exception when the request fails
     */
    @Test
    public void parsesOpenSubTasksFromSearch() throws Exception {
        final AtomicReference<String> method = new AtomicReference<>();
        final AtomicReference<String> path = new AtomicReference<>();
        final AtomicReference<String> authorization = new AtomicReference<>();
        final HttpServer server = stub(200, SEARCH_REPLY, method, path,
                authorization);
        try {
            final JiraSubTaskCatalog catalog = new JiraSubTaskCatalog(
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    "user@example.org", "token", Duration.ofSeconds(3));
            final ExceptionalResponse<List<SubTask>> found = catalog.findAll();
            assertTrue(found.wasNoError());
            assertEquals(2, found.response().size());
            assertEquals("SP-2", found.response().get(0).id());
            assertEquals("Second task", found.response().get(0).title());
            assertEquals("SP-1", found.response().get(1).id());
            // Read-only: every call is a GET of the current search
            // endpoint with Basic credentials.
            assertEquals("GET", method.get());
            assertEquals("/rest/api/3/search/jql", path.get());
            assertTrue(authorization.get().startsWith("Basic "));
        } finally {
            server.stop(0);
        }
    }

    /**
     * A non-200 reply fails the response, as an unreachable or erroring
     * Jira does.
     *
     * @throws Exception when the request fails
     */
    @Test
    public void failsOnNon200() throws Exception {
        final HttpServer server = stub(500, "{}", new AtomicReference<>(),
                new AtomicReference<>(), new AtomicReference<>());
        try {
            final JiraSubTaskCatalog catalog = new JiraSubTaskCatalog(
                    "http://127.0.0.1:" + server.getAddress().getPort(),
                    "user@example.org", "token", Duration.ofSeconds(3));
            assertTrue(catalog.findAll().wasError());
        } finally {
            server.stop(0);
        }
    }

    private static HttpServer stub(final int status, final String body,
            final AtomicReference<String> method,
            final AtomicReference<String> path,
            final AtomicReference<String> authorization) throws IOException {
        final HttpServer server = HttpServer.create(
                new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/rest/api/3/search/jql", (final var exchange) -> {
            method.set(exchange.getRequestMethod());
            path.set(exchange.getRequestURI().getPath());
            authorization.set(
                    exchange.getRequestHeaders().getFirst("Authorization"));
            final byte[] reply = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, reply.length);
            final OutputStream out = exchange.getResponseBody();
            out.write(reply);
            out.close();
            exchange.close();
        });
        server.start();
        return server;
    }
}
