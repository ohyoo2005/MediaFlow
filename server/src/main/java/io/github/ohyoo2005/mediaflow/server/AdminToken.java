package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.Desktop;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The token in force: the configured one, else the one stored in the data directory (created by a
 * double-click start, or on request for containers, where loopback-only access would be unusable).
 */
@Component
class AdminToken {

    private static final Logger log = LoggerFactory.getLogger(AdminToken.class);

    private final String value;

    AdminToken(MediaFlowProperties properties) {
        this.value = resolve(properties);
    }

    private static String resolve(MediaFlowProperties properties) {
        if (!properties.adminToken().isEmpty()) return properties.adminToken();
        var stored = Desktop.readToken(properties.dataDirectory());
        if (stored.isPresent() || !properties.generateAdminToken()) return stored.orElse("");
        try {
            String created = Desktop.adminToken(properties.dataDirectory());
            // shown once: this is how the owner of a new container learns it
            log.info("no mediaflow.admin-token configured; generated one: {}", created);
            return created;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot store an admin token", e);
        }
    }

    /** Empty when there is none. */
    String value() {
        return value;
    }
}
