package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.AuditLog;
import io.github.ohyoo2005.mediaflow.core.Autostart;
import io.github.ohyoo2005.mediaflow.core.Desktop;
import io.github.ohyoo2005.mediaflow.core.Importer;
import io.github.ohyoo2005.mediaflow.core.LogCipher;
import io.github.ohyoo2005.mediaflow.core.SafeFetcher;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URI;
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

/** What the first-run guide needs: the state of this installation, list previews, start at sign-in. */
@RestController
class SystemController {

    /** @param autostart null where this is not a desktop application */
    record View(boolean needsSetup, Boolean autostart, String player, List<String> playlists,
                boolean tokenReplaceable, boolean logs) {}

    record AutostartChange(boolean enabled) {}

    record ImportRequest(String url, boolean lan, String content) {}

    /** @param location what to add as the source */
    record ImportResult(String location, Importer.Preview preview) {}

    private final IptvController iptv;
    private final MediaFlowProperties properties;
    private final AdminToken token;
    private final StreamKeys keys;
    private final Autostart autostart;
    private final PrimaryConnector primary;

    private final AuditLog audit;
    private final LogCipher cipher;

    SystemController(IptvController iptv, MediaFlowProperties properties, AdminToken token, StreamKeys keys,
                     Autostart autostart, PrimaryConnector primary, AuditLog audit, LogCipher cipher) {
        this.audit = audit;
        this.cipher = cipher;
        this.iptv = iptv;
        this.properties = properties;
        this.token = token;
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
                playlists(), token.replaceable(), Files.isRegularFile(logFile()));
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

    /** For a token that may have leaked. */
    @PostMapping("/api/v1/system/token")
    ResponseEntity<Map<String, String>> replaceToken(HttpServletRequest request) throws IOException {
        requireToken();
        if (!token.replaceable()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "the token is set in the configuration file; change it there"));
        }
        audit.record(request.getRemoteAddr(), "token.replace", "");
        return ResponseEntity.ok(Map.of("token", token.replace()));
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

    /** Shows what a list contains. Nothing is authorized or configured by this. */
    @PostMapping("/api/v1/import/preview")
    ImportResult preview(@RequestBody ImportRequest request) throws IOException, InterruptedException {
        requireToken();
        if (request.content() != null) {
            String location = Importer.store(properties.dataDirectory(), request.content());
            return new ImportResult(location, Importer.preview(request.content()));
        }
        if (request.url() == null) throw new IllegalArgumentException("url or content is required");
        String url = request.url().strip();
        URI.create(url);
        return new ImportResult(url, Importer.preview(Importer.fetch(url, request.lan())));
    }

    private void requireToken() {
        if (token.value().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "set mediaflow.admin-token to manage settings");
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
    }

    @ExceptionHandler(SafeFetcher.Denied.class)
    ResponseEntity<Map<String, String>> denied(SafeFetcher.Denied e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IOException.class)
    ResponseEntity<Map<String, String>> unreachable(IOException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of("error", "the list could not be read: " + e.getMessage()));
    }
}
