package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Alibaba Cloud DNS (alidns), signed with the RPC signature version 1.0. */
public final class AliyunDns implements DnsProvider {

    private static final Pattern RECORD = Pattern.compile("\"RecordId\"\\s*:\\s*\"([\\w-]+)\"");

    private final String keyId;
    private final String secret;
    private final URI api;

    public AliyunDns(String keyId, String secret, URI api) {
        this.keyId = keyId;
        this.secret = secret;
        this.api = api;
    }

    @Override
    public Published publish(String name, String value) throws IOException, InterruptedException {
        IOException last = new IOException("no zone for " + name);
        // the account's zone is one of the parent names: try the longest first
        for (int dot = name.indexOf('.'); dot > 0 && name.indexOf('.', dot + 1) > 0; dot = name.indexOf('.', dot + 1)) {
            try {
                String answer = call("AddDomainRecord", Map.of("DomainName", name.substring(dot + 1),
                        "RR", name.substring(0, dot), "Type", "TXT", "Value", value));
                var id = RECORD.matcher(answer);
                if (!id.find()) throw new IOException("aliyun: no record id in the answer");
                String record = id.group(1);
                return () -> call("DeleteDomainRecord", Map.of("RecordId", record));
            } catch (DnsApi.Refused e) {
                last = e;
            }
        }
        throw last;
    }

    private String call(String action, Map<String, String> extra) throws IOException, InterruptedException {
        var params = new LinkedHashMap<String, String>(extra);
        params.put("Action", action);
        params.put("Format", "JSON");
        params.put("Version", "2015-01-09");
        params.put("AccessKeyId", keyId);
        params.put("SignatureMethod", "HMAC-SHA1");
        params.put("SignatureVersion", "1.0");
        params.put("SignatureNonce", UUID.randomUUID().toString());
        params.put("Timestamp", Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
        String signature = signature(params, secret);
        params.put("Signature", signature);
        return DnsApi.send("aliyun", HttpRequest.newBuilder(api.resolve("/?" + query(params))).GET());
    }

    static String signature(Map<String, String> parameters, String secret) {
        String toSign = "GET&%2F&" + encode(query(new TreeMap<>(parameters)));
        try {
            var mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec((secret + "&").getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(toSign.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String query(Map<String, String> parameters) {
        return parameters.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    /** RFC 3986, which the signature requires. */
    private static String encode(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8)
                .replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
    }
}
