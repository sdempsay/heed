package org.dempsay.pulse;

import java.net.InetSocketAddress;

import com.sun.net.httpserver.HttpServer;

import org.dempsay.utils.exceptional.api.ExceptionalResponse;
import org.dempsay.utils.exceptional.api.ExceptionalSupplier;

/**
 * Thin adapter over the JDK {@link HttpServer}; no framework.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class HttpAdapter implements AutoCloseable {
    private final HttpServer server;

    private HttpAdapter(final HttpServer server) {
        this.server = server;
    }

    /**
     * Starts a server bound to the configured interface.
     *
     * @param config service configuration
     * @return response wrapping the started adapter, or an error response
     * @since 1.0.0
     */
    public static ExceptionalResponse<HttpAdapter> start(final HeedConfig config) {
        return ExceptionalSupplier.of(() -> {
            final HttpServer server = HttpServer.create(
                    new InetSocketAddress(config.bindAddress(), config.port()), 0);
            server.start();
            return new HttpAdapter(server);
        }).execute();
    }

    /**
     * Returns the address the server is bound to.
     *
     * @return the bound address, including the actual port when an
     *         ephemeral port was configured
     * @since 1.0.0
     */
    public InetSocketAddress address() {
        return server.getAddress();
    }

    /**
     * Stops the server and releases its listening socket.
     *
     * @since 1.0.0
     */
    @Override
    public void close() {
        server.stop(0);
    }
}
