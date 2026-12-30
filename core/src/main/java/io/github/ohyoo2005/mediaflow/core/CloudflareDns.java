package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.net.URI;

public final class CloudflareDns implements DnsProvider {

    public CloudflareDns(String token, URI api) {}

    @Override
    public Published publish(String name, String value) throws IOException {
        return () -> {};
    }
}
