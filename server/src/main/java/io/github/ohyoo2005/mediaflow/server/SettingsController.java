package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.UserSettings;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class SettingsController {

    record View(int refreshHours, String fetchProxy, boolean https, String domain, String email, String challenge,
                String dnsProvider, String dnsKeyId, boolean hasDnsSecret, boolean damaged,
                HttpsService.Status status) {}

    record Change(int refreshHours, String fetchProxy, boolean https, String domain, String email, String challenge,
                  String dnsProvider, String dnsKeyId, String dnsSecret, boolean acceptTerms) {}

    private final RuntimeSettings settings;
    private final HttpsService https;

    SettingsController(RuntimeSettings settings, HttpsService https) {
        this.settings = settings;
        this.https = https;
    }

    @GetMapping("/api/v1/settings")
    View get() {
        var s = settings.current();
        return new View(s.refreshHours(), s.fetchProxy(), s.https(), s.domain(), s.email(), s.challenge(),
                s.dnsProvider(), s.dnsKeyId(), !s.dnsSecret().isEmpty(), settings.damaged(), https.status());
    }

    @PutMapping("/api/v1/settings")
    ResponseEntity<Object> put(@RequestBody Change change) throws IOException {
        var old = settings.current();
        try {
            if (change.https() && !old.https() && !change.acceptTerms()) {
                throw new IllegalArgumentException("acceptTerms: the certificate authority's terms must be accepted");
            }
            String secret = text(change.dnsSecret());
            // a stored secret belongs to its provider
            if (secret.isEmpty() && text(change.dnsProvider()).equals(old.dnsProvider())) secret = old.dnsSecret();
            settings.save(new UserSettings(change.refreshHours(), text(change.fetchProxy()), change.https(),
                    text(change.domain()).toLowerCase(java.util.Locale.ROOT), text(change.email()),
                    text(change.challenge()), text(change.dnsProvider()), text(change.dnsKeyId()), secret));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
        https.maintain();
        return ResponseEntity.ok(get());
    }

    private static String text(String value) {
        return value == null ? "" : value.strip();
    }
}
