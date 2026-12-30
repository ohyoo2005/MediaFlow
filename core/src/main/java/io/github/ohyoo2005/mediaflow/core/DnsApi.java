package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Shared transport of the DNS providers. Errors never repeat the request: it carries credentials. */
final class DnsApi {

    static final class Refused extends IOException {
        private static final long serialVersionUID = 1L;

        Refused(String message) { super(message); }
    }

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private DnsApi() {}

    static String send(String provider, HttpRequest.Builder request) throws IOException, InterruptedException {
        try (var client = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()) {
            var response = client.send(request.timeout(TIMEOUT).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                String body = response.body();
                throw new Refused(provider + ": http_" + response.statusCode()
                        + (body.isBlank() ? "" : " " + body.substring(0, Math.min(body.length(), 200))));
            }
            return response.body();
        }
    }
}
