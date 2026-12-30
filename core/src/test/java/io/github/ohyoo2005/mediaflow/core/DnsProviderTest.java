package io.github.ohyoo2005.mediaflow.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class DnsProviderTest {

    private final List<String> calls = new ArrayList<>();

    private HttpServer api(Function<String, String> answer) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String call = exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                    + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            calls.add(call);
            byte[] body = answer.apply(call).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(body.length == 0 ? 400 : 200, body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static URI at(HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** The worked example from Alibaba Cloud's signature documentation. */
    @Test
    void aliyunSignatureMatchesThePublishedExample() {
        var params = new LinkedHashMap<String, String>();
        params.put("Timestamp", "2016-02-23T12:46:24Z");
        params.put("Format", "XML");
        params.put("AccessKeyId", "testid");
        params.put("Action", "DescribeRegions");
        params.put("SignatureMethod", "HMAC-SHA1");
        params.put("SignatureNonce", "3ee8c1b8-83d3-44af-a94f-4e0ad82fd6cf");
        params.put("Version", "2014-05-26");
        params.put("SignatureVersion", "1.0");
        assertEquals("OLeaidS1JvxuMvnyHOwuJ+uX5qY=", AliyunDns.signature(params, "testsecret"));
    }

    @Test
    void aliyunAddsAndRemovesTheRecordInTheRightZone() throws Exception {
        var server = api(call -> call.contains("DomainName=tv.example.org") ? ""
                : call.contains("AddDomainRecord") ? "{\"RequestId\":\"r\",\"RecordId\":\"42\"}" : "{}");
        try {
            var dns = new AliyunDns("id", "secret", at(server));
            dns.publish("_acme-challenge.tv.example.org", "v").remove();
            assertTrue(calls.stream().anyMatch(c -> c.contains("RR=_acme-challenge.tv&")
                    || c.contains("RR=_acme-challenge.tv ")), calls.toString());
            assertTrue(calls.getLast().contains("DeleteDomainRecord") && calls.getLast().contains("RecordId=42"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void cloudflareAddsAndRemovesTheRecord() throws Exception {
        var server = api(call -> call.contains("zones?name=example.org") ? "{\"result\":[{\"id\":\"z1\"}]}"
                : call.startsWith("GET") ? "{\"result\":[]}" : "{\"result\":{\"id\":\"r9\"},\"success\":true}");
        try {
            new CloudflareDns("token", at(server)).publish("_acme-challenge.tv.example.org", "v").remove();
            assertTrue(calls.stream().anyMatch(c -> c.startsWith("POST /client/v4/zones/z1/dns_records")
                    && c.contains("\"content\":\"v\"")), calls.toString());
            assertTrue(calls.getLast().startsWith("DELETE /client/v4/zones/z1/dns_records/r9"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aRefusedRequestIsAnErrorWithoutTheSecret() throws Exception {
        var server = api(call -> "");
        try {
            var failure = assertThrows(IOException.class,
                    () -> new CloudflareDns("sekret-token", at(server)).publish("_acme-challenge.a.example.org", "v"));
            assertTrue(!failure.getMessage().contains("sekret"), failure.getMessage());
        } finally {
            server.stop(0);
        }
    }
}
