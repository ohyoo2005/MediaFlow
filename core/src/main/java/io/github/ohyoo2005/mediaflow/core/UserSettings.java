package io.github.ohyoo2005.mediaflow.core;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Set;

/** What can be changed in the web page. The DNS secret is never printed. */
public record UserSettings(int refreshHours, String fetchProxy, boolean https, String domain, String email,
                           String challenge, String dnsProvider, String dnsKeyId, String dnsSecret) {

    private static final Set<String> CHALLENGES = Set.of("http-01", "dns-01");
    private static final Set<String> PROVIDERS = Set.of("aliyun", "cloudflare");

    public static UserSettings defaults() {
        return new UserSettings(6, "", false, "", "", "http-01", "", "", "");
    }

    /** @throws IllegalArgumentException starting with the name of the offending field */
    public void validate() {
        require(refreshHours >= 1 && refreshHours <= 168, "refreshHours: 1 to 168");
        require(fetchProxy.isEmpty() || proxyAddress() != null, "fetchProxy: http://host:port");
        require(CHALLENGES.contains(challenge), "challenge: http-01 or dns-01");
        if (!https) return;
        require(domain.length() <= 253 && domain.matches("(?i)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")
                && !domain.matches("(?i).*\\.(local|lan|home|internal|localhost)"), "domain: a public host name");
        require(email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"), "email: an address for expiry notices");
        if (challenge.equals("dns-01")) {
            require(PROVIDERS.contains(dnsProvider), "dnsProvider: aliyun or cloudflare");
            require(!dnsProvider.equals("aliyun") || !dnsKeyId.isBlank(), "dnsKeyId: required");
            require(!dnsSecret.isBlank(), "dnsSecret: required");
        }
    }

    /** @return null when no usable proxy is set */
    public InetSocketAddress proxyAddress() {
        try {
            var uri = new URI(fetchProxy);
            if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getPort() < 1
                    || uri.getPort() > 65535 || uri.getUserInfo() != null) {
                return null;
            }
            return InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort());
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    @Override
    public String toString() {
        return "UserSettings[https=" + https + ", domain=" + domain + ", challenge=" + challenge + "]";
    }
}
