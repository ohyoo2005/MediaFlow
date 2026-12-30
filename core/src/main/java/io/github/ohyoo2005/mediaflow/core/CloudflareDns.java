package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.regex.Pattern;

/** Cloudflare DNS with an API token allowed to edit the zone's records. */
public final class CloudflareDns implements DnsProvider {

    private static final Pattern ID = Pattern.compile("\"result\"\\s*:\\s*\\[?\\s*\\{\\s*\"id\"\\s*:\\s*\"(\\w+)\"");

    private final String token;
    private final URI api;

    public CloudflareDns(String token, URI api) {
        this.token = token;
        this.api = api;
    }

    @Override
    public Published publish(String name, String value) throws IOException, InterruptedException {
        // the value is an ACME digest and the name a validated host name: neither needs escaping
        if (!name.matches("[A-Za-z0-9._-]+") || !value.matches("[A-Za-z0-9_-]+")) {
            throw new IOException("cloudflare: unexpected record");
        }
        String zone = null;
        for (int dot = name.indexOf('.'); zone == null && dot > 0 && name.indexOf('.', dot + 1) > 0;
                dot = name.indexOf('.', dot + 1)) {
            var found = ID.matcher(send(request("/client/v4/zones?name=" + name.substring(dot + 1)).GET()));
            if (found.find()) zone = found.group(1);
        }
        if (zone == null) throw new IOException("cloudflare: no zone for " + name);
        String records = "/client/v4/zones/" + zone + "/dns_records";
        var id = ID.matcher(send(request(records).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"type\":\"TXT\",\"name\":\"" + name
                        + "\",\"content\":\"" + value + "\",\"ttl\":60}"))));
        if (!id.find()) throw new IOException("cloudflare: no record id in the answer");
        String record = records + "/" + id.group(1);
        return () -> send(request(record).DELETE());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(api.resolve(path)).header("Authorization", "Bearer " + token);
    }

    private static String send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return DnsApi.send("cloudflare", request);
    }
}
