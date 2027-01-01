package io.github.ohyoo2005.mediaflow.core;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Default-deny allowlist. It cannot judge copyright; it only enforces what the owner has declared,
 * so every grant must state the basis on which the content may be played.
 */
public final class AuthorizationPolicy {

    /**
     * @param host       exact host name, or "*.example.org" for sub-domains only
     * @param pathPrefix optional; matches whole path segments
     * @param basis      why playback is authorized (required)
     * @param validUntil optional expiry date, inclusive
     * @param lan        true only for devices inside the home network
     */
    public record Grant(String id, String host, String pathPrefix, String basis, LocalDate validUntil, boolean lan) {
        public Grant {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("grant id is required");
            if (host == null || host.isBlank() || host.equals("*") || host.equals("*."))
                throw new IllegalArgumentException("grant " + id + ": a specific host is required");
            if (host.startsWith("*.") && host.indexOf('.', 2) < 0)
                throw new IllegalArgumentException("grant " + id + ": wildcard is too broad: " + host);
            if (basis == null || basis.isBlank())
                throw new IllegalArgumentException("grant " + id + ": authorization basis is required");
            host = host.toLowerCase(Locale.ROOT);
        }
    }

    public record Decision(boolean allowed, String reason, Grant grant) {
        static Decision deny(String reason) { return new Decision(false, reason, null); }
    }

    private static final Set<String> SCHEMES = Set.of("http", "https", "rtsp", "rtmp");

    private volatile Index index;
    private volatile boolean httpsRequired;
    private final List<String> blockedKeywords;
    private final Clock clock;

    public AuthorizationPolicy(List<Grant> grants, List<String> blockedKeywords, Clock clock) {
        this.index = Index.of(grants);
        this.blockedKeywords = blockedKeywords.stream().filter(k -> !k.isBlank())
                .map(k -> k.toLowerCase(Locale.ROOT)).toList();
        this.clock = clock;
    }

    void replaceGrants(List<Grant> next) {
        index = Index.of(next);
    }

    /** Grants by host: lists of thousands of hosts must not make every check walk all of them. */
    private record Index(Map<String, List<Grant>> exact, List<Grant> wildcards) {
        static Index of(List<Grant> grants) {
            var exact = new HashMap<String, List<Grant>>();
            var wildcards = new ArrayList<Grant>();
            for (Grant grant : grants) {
                if (grant.host().startsWith("*.")) wildcards.add(grant);
                else exact.computeIfAbsent(grant.host(), h -> new ArrayList<>()).add(grant);
            }
            return new Index(exact, wildcards);
        }

        /** Grants naming the host come before wildcard ones. */
        List<Grant> covering(String host) {
            var found = new ArrayList<>(exact.getOrDefault(host, List.of()));
            for (Grant grant : wildcards) {
                if (host.endsWith(grant.host().substring(1))) found.add(grant);
            }
            return found;
        }
    }

    /** Refuses plain HTTP except to devices inside the home. */
    public AuthorizationPolicy requireHttps(boolean required) {
        httpsRequired = required;
        return this;
    }

    public Decision check(String url) {
        URI uri;
        try {
            uri = new URI(url.strip());
        } catch (URISyntaxException e) {
            return Decision.deny("invalid_url");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!SCHEMES.contains(scheme)) return Decision.deny("scheme_not_allowed");
        if (uri.getHost() == null) return Decision.deny("invalid_url");
        if (uri.getRawUserInfo() != null) return Decision.deny("credentials_in_url");
        String lower = url.toLowerCase(Locale.ROOT);
        for (String keyword : blockedKeywords) {
            if (lower.contains(keyword)) return Decision.deny("blocked_keyword");
        }
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        String loweredPath = path.toLowerCase(Locale.ROOT);
        if (loweredPath.contains("..") || loweredPath.contains("%2e") || loweredPath.contains("%2f")
                || loweredPath.contains("%5c")) {
            return Decision.deny("ambiguous_path");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        LocalDate today = LocalDate.now(clock);
        boolean expired = false;
        for (Grant grant : index.covering(host)) {
            if (!pathMatches(grant.pathPrefix(), path)) continue;
            if (grant.validUntil() != null && today.isAfter(grant.validUntil())) {
                expired = true;
                continue;
            }
            if ((scheme.equals("rtsp") || scheme.equals("rtmp")) && !grant.lan()) {
                return Decision.deny("rtsp_only_for_lan");
            }
            if (scheme.equals("http") && httpsRequired && !grant.lan()) return Decision.deny("insecure_transport");
            return new Decision(true, "granted", grant);
        }
        return Decision.deny(expired ? "grant_expired" : "no_grant");
    }

    private static boolean pathMatches(String prefix, String path) {
        if (prefix == null || prefix.isBlank() || prefix.equals("/")) return true;
        String base = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
        return path.equals(base) || path.startsWith(base + "/");
    }
}
