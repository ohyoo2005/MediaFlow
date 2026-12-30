package io.github.ohyoo2005.mediaflow.core;

import java.net.InetSocketAddress;

/** What can be changed in the web page. */
public record UserSettings(int refreshHours, String fetchProxy, boolean https, String domain, String email,
                           String challenge, String dnsProvider, String dnsKeyId, String dnsSecret) {

    public static UserSettings defaults() {
        return new UserSettings(6, "", false, "", "", "http-01", "", "", "");
    }

    public void validate() {}

    public InetSocketAddress proxyAddress() {
        return null;
    }
}
