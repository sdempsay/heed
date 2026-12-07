package org.dempsay.pulse;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;

import com.sun.net.httpserver.HttpServer;
import org.junit.Test;

import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link HttpAdapter}.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class HttpAdapterTest {

    @Test
    public void startsOnConfiguredAddressAndStopsCleanly() throws Exception {
        final HeedConfig config = new HeedConfig(
                InetAddress.getLoopbackAddress(),
                0,
                WorkingHours.defaults(),
                HeedConfig.DEFAULT_OLLAMA_URL,
                "test-api-key",
                HeedConfig.DEFAULT_IDLE_THRESHOLD);

        final ExceptionalResponse<HttpAdapter> response = HttpAdapter.start(config);
        assertTrue(response.wasNoError());

        final HttpAdapter adapter = response.response();
        final InetSocketAddress bound = adapter.address();
        assertTrue(bound.getAddress().isLoopbackAddress());
        assertFalse(bound.getAddress().isAnyLocalAddress());

        adapter.close();

        // A clean stop releases the listening socket: the same address can be rebound.
        final HttpServer rebinder = HttpServer.create(bound, 0);
        rebinder.stop(0);
    }

    @Test
    public void rejectsWildcardBindAddress() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new HeedConfig(
                InetAddress.getByName("0.0.0.0"),
                8080,
                WorkingHours.defaults(),
                HeedConfig.DEFAULT_OLLAMA_URL,
                "test-api-key",
                HeedConfig.DEFAULT_IDLE_THRESHOLD));
    }
}
