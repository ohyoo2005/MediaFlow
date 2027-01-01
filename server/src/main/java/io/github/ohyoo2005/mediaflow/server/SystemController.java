package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.AdminCredential;
import io.github.ohyoo2005.mediaflow.core.AuditLog;
import io.github.ohyoo2005.mediaflow.core.Autostart;
import io.github.ohyoo2005.mediaflow.core.Desktop;
import io.github.ohyoo2005.mediaflow.core.LogCipher;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** The state of this installation: password, start at sign-in, addresses for other devices, log. */
@RestController
class SystemController {

    /** @param autostart null where this is not a desktop application */
    record View(boolean needsSetup, Boolean autostart, String player, List<String> playlists,
                boolean passwordInitial, boolean passwordChangeable, boolean logs) {}

    record AutostartChange(boolean enabled) {}

    record PasswordChange(String current, String password) {}

    private final IptvController iptv;
    private final MediaFlowProperties properties;
    private final AdminCredential credential;
    private final StreamKeys keys;
    private final Autostart autostart;
    private final PrimaryConnector primary;

    private final AuditLog audit;
    private final LogCipher cipher;

    SystemController(IptvController iptv, MediaFlowProperties properties, AdminCredential credential, StreamKeys keys,
                     Autostart autostart, PrimaryConnector primary, AuditLog audit, LogCipher cipher) {
        this.audit = audit;
        this.cipher = cipher;
        this.iptv = iptv;
        this.properties = properties;
        this.credential = credential;
        this.keys = keys;
        this.autostart = autostart;
        this.primary = primary;
    }

    private static boolean desktop() {
        return Boolean.getBoolean(Launcher.ACTIVE);
    }

    @GetMapping("/api/v1/system")
    View get() throws SocketException {
        return new View(iptv.empty(), desktop() ? autostart.enabled() : null, "/player/index.html" + keys.tokenQuery(),
                playlists(), credential.initialPassword().isPresent(), credential.changeable(), Files.isRegularFile(logFile()));
    }

    /** The addresses other devices in the home can use. */
    private List<String> playlists() throws SocketException {
        if (!properties.publicUrl().isBlank()) {
            return List.of(properties.publicUrl().replaceAll("/+$", "") + "/playlist.m3u" + keys.tokenQuery());
        }
        var found = new ArrayList<String>();
        for (var network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!network.isUp() || network.isLoopback() || network.isVirtual()) continue;
            for (var address : Collections.list(network.getInetAddresses())) {
                if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                    found.add("http://" + address.getHostAddress() + ":" + primary.get().getLocalPort()
                            + "/playlist.m3u" + keys.tokenQuery());
                }
            }
        }
        return found;
    }

    /** Replaces the initial password, or changes the owner's own. */
    @PostMapping("/api/v1/system/password")
    ResponseEntity<Map<String, String>> password(@RequestBody PasswordChange change, HttpServletRequest request)
            throws IOException {
        requireToken();
        if (!credential.changeable()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "the token is set in the configuration file; change it there"));
        }
        // someone at an unattended browser must not be able to lock the owner out
        if (!credential.matches(change.current())) {
            return ResponseEntity.badRequest().body(Map.of("error", "the current password is not right"));
        }
        try {
            credential.choose(change.password());
        } catch (IOException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "could not be saved; the old password is still in force"));
        }
        audit.record(request.getRemoteAddr(), "password.change", "");
        return ResponseEntity.ok(Map.of());
    }

    private Path logFile() {
        return properties.dataDirectory().resolve(EncryptedLog.FILE);
    }

    /** The recent application log, readable again for whoever holds the admin token. */
    @GetMapping(value = "/api/v1/logs", produces = "text/plain;charset=UTF-8")
    String logs() throws IOException {
        requireToken();
        return EncryptedLog.read(properties.dataDirectory(), cipher, 2000);
    }

    @PutMapping("/api/v1/system/autostart")
    ResponseEntity<Object> autostart(@RequestBody AutostartChange change) {
        requireToken();
        if (!desktop()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "only the desktop application can start at sign-in"));
        }
        try {
            if (change.enabled()) {
                autostart.enable(Desktop.startCommand(System.getProperty("jpackage.app-path"),
                        ProcessHandle.current().info().command().orElse("java"),
                        System.getProperty("java.class.path")));
            } else {
                autostart.disable();
            }
        } catch (IOException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "cannot change the start at sign-in: " + e.getMessage()));
        }
        return ResponseEntity.ok(Map.of("enabled", autostart.enabled()));
    }

    private void requireToken() {
        if (!credential.enabled()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "set mediaflow.admin-token to manage settings");
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
    }
}
