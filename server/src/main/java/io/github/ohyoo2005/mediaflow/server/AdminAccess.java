package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.AdminCredential;
import java.io.IOException;
import java.io.UncheckedIOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;

@Configuration
class AdminAccess {

    private static final Logger log = LoggerFactory.getLogger(AdminAccess.class);

    /**
     * The configured token, else the owner's password, else an initial one (made by a double-click start,
     * or on request for containers, where loopback-only access would be unusable).
     */
    @Bean
    @DependsOn("dataDirectoryLock")
    AdminCredential adminCredential(MediaFlowProperties properties) {
        try {
            var credential = new AdminCredential(properties.dataDirectory(), properties.adminToken(),
                    properties.generateAdminToken());
            if (credential.initialPassword().isPresent()) {
                // a log is copied around; the password is only ever in its own private file
                log.info("the initial admin password is in {}; it has to be replaced on first sign-in",
                        properties.dataDirectory().resolve("admin-token"));
            }
            return credential;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot store an admin password", e);
        }
    }
}
