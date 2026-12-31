package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.Desktop;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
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

    private final Path data;
    private final boolean configured;
    private volatile String value;

    AdminToken(MediaFlowProperties properties) {
        this.data = properties.dataDirectory();
        this.configured = !properties.adminToken().isEmpty();
        this.value = resolve(properties);
    }

    /** False when the configuration file fixes it: only an edit there can change it then. */
    boolean replaceable() {
        return !configured && !value.isEmpty();
    }

    /** The old token stops working at once. */
    synchronized String replace() throws IOException {
        value = Desktop.replaceAdminToken(data);
        return value;
    }

    private static String resolve(MediaFlowProperties properties) {
        if (!properties.adminToken().isEmpty()) return properties.adminToken();
        var stored = Desktop.readToken(properties.dataDirectory());
        if (stored.isPresent() || !properties.generateAdminToken()) return stored.orElse("");
        try {
            String created = Desktop.adminToken(properties.dataDirectory());
            // a log is copied around; the token is only ever in its own private file
            log.info("no mediaflow.admin-token configured; generated one and stored it in {}",
                    properties.dataDirectory().resolve("admin-token"));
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
