package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.net.URI;
import java.util.Map;

public final class AliyunDns implements DnsProvider {

    public AliyunDns(String keyId, String secret, URI api) {}

    static String signature(Map<String, String> parameters, String secret) {
        return "";
    }

    @Override
    public Published publish(String name, String value) throws IOException {
        return () -> {};
    }
}
