package net.simforge.refdata.airports.service.chartfox;

import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * One GET request, with a size limit and time limits.
 */
@Component
public class Http {
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 20_000;
    private static final long TOTAL_TIMEOUT_MS = 60_000;

    public static class Response {
        final int status;
        final byte[] body;
        final Integer retryAfterSeconds;

        public Response(final int status, final byte[] body, final Integer retryAfterSeconds) {
            this.status = status;
            this.body = body;
            this.retryAfterSeconds = retryAfterSeconds;
        }
    }

    /**
     * @param bearer the access token, or null for a request without authorisation
     */
    public Response get(final String url, final String bearer, final int maxBytes) throws IOException {
        if (!url.startsWith("https://")) {
            throw new IOException("Not an https address");
        }
        final HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setRequestProperty("User-Agent", "simforge-charts/1.0");
        if (bearer != null) {
            connection.setRequestProperty("Authorization", "Bearer " + bearer);
            connection.setRequestProperty("Accept", "application/json");
            connection.setInstanceFollowRedirects(false); // the token must not travel anywhere else
        }
        try {
            final int status = connection.getResponseCode();
            if (status != 200) {
                return new Response(status, new byte[0], parseSeconds(connection.getHeaderField("Retry-After")));
            }
            final long deadline = System.currentTimeMillis() + TOTAL_TIMEOUT_MS;
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = connection.getInputStream()) {
                final byte[] buffer = new byte[16 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    if (out.size() > maxBytes) {
                        throw new IOException("The answer is larger than " + maxBytes + " bytes");
                    }
                    if (System.currentTimeMillis() > deadline) {
                        throw new IOException("The answer takes too long");
                    }
                }
            }
            return new Response(status, out.toByteArray(), null);
        } finally {
            connection.disconnect();
        }
    }

    private static Integer parseSeconds(final String value) {
        try {
            return value != null ? Integer.valueOf(value.trim()) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
