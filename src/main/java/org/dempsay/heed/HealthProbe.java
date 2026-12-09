package org.dempsay.heed;

import java.net.HttpURLConnection;
import java.net.URI;

/** Small JRE-only probe used by the container health check. */
public final class HealthProbe {
    private HealthProbe() {
    }

    public static void main(final String[] arguments) throws Exception {
        final String host = System.getenv().getOrDefault("HEED_HEALTH_HOST", "127.0.0.1");
        final String port = System.getenv().getOrDefault("HEED_PORT", "18765");
        final HttpURLConnection connection = (HttpURLConnection) URI.create(
                "http://" + host + ":" + port + "/health").toURL().openConnection();
        connection.setConnectTimeout(3000);
        connection.setReadTimeout(3000);
        if (connection.getResponseCode() != 200) {
            throw new IllegalStateException("health status " + connection.getResponseCode());
        }
    }
}
