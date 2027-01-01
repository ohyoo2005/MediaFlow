package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.AdminCredential;
import io.github.ohyoo2005.mediaflow.core.AuditLog;
import io.github.ohyoo2005.mediaflow.core.AuthorizationPolicy;
import io.github.ohyoo2005.mediaflow.core.ConfigService;
import io.github.ohyoo2005.mediaflow.core.Importer;
import io.github.ohyoo2005.mediaflow.core.ListCheck;
import io.github.ohyoo2005.mediaflow.core.SafeFetcher;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Adding a list: see what is in it, try it with the hosts the owner allows, then choose. */
@RestController
class ImportController {

    record ImportRequest(String url, boolean lan, String content) {}

    /**
     * @param location what to add as the source
     * @param lan      the list itself is served from the home network
     */
    record ImportResult(String location, Importer.Preview preview, boolean lan) {}

    record CheckRequest(String location, List<String> channels, List<ListCheck.Allowed> hosts, String basis) {}

    private final MediaFlowProperties properties;
    private final AdminCredential credential;
    private final AuditLog audit;
    private final ListCheck check;

    ImportController(MediaFlowProperties properties, AdminCredential credential, AuditLog audit,
                     ConfigService config, ConfigService.Base base, Clock clock) {
        this.properties = properties;
        this.credential = credential;
        this.audit = audit;
        var rules = new ListCheck.Rules(
                () -> Stream.concat(base.grants().stream(), config.current().grants().stream()).toList(),
                properties.blockedKeywords(), properties.requireHttps(), clock);
        this.check = new ListCheck(rules, properties.probeTimeout(),
                MediaFlowApplication.tool(properties.ffprobe()));
    }

    /** Shows what a list contains. Nothing is authorized or configured by this. */
    @PostMapping("/api/v1/import/preview")
    ImportResult preview(@RequestBody ImportRequest request) throws IOException, InterruptedException {
        requireToken();
        if (request.content() != null) {
            String location = Importer.store(properties.dataDirectory(), request.content());
            return new ImportResult(location, Importer.preview(request.content()), false);
        }
        if (request.url() == null) throw new IllegalArgumentException("url or content is required");
        String url = request.url().strip();
        boolean lan = lan(url, request.lan());
        return new ImportResult(url, Importer.preview(Importer.fetch(url, lan)), lan);
    }

    private static boolean lan(String url, boolean declared) {
        String host = URI.create(url).getHost();
        return declared || host != null && Importer.isHome(host);
    }

    /** Naming the hosts here is the owner's authorization for trying them; it is recorded. */
    @PostMapping("/api/v1/import/check")
    ResponseEntity<Object> start(@RequestBody CheckRequest request, HttpServletRequest http)
            throws IOException, InterruptedException {
        requireToken();
        if (request.location() == null || request.hosts() == null || request.basis() == null
                || request.basis().isBlank()) {
            throw new IllegalArgumentException("location, hosts and basis are required");
        }
        String location = request.location();
        String content = Importer.read(properties.dataDirectory(), location,
                location.startsWith("http") && lan(location, false));
        var channels = request.channels() == null ? Set.<String>of() : Set.copyOf(request.channels());
        if (!check.start(content, channels, request.hosts(), request.basis())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", "a check is already running"));
        }
        audit.record(http.getRemoteAddr(), "import.check",
                request.hosts().size() + " hosts allowed for checking; basis: " + request.basis());
        return ResponseEntity.accepted().body(check.progress(0));
    }

    @GetMapping("/api/v1/import/check")
    ListCheck.Progress progress(@RequestParam(defaultValue = "0") int from) {
        requireToken();
        return check.progress(from);
    }

    @DeleteMapping("/api/v1/import/check")
    ListCheck.Progress cancel() {
        requireToken();
        check.cancel();
        return check.progress(0);
    }

    @PreDestroy
    void close() {
        check.close();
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
