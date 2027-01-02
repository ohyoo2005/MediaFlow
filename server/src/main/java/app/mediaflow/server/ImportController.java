package app.mediaflow.server;

import app.mediaflow.core.AdminCredential;
import app.mediaflow.core.Importer;
import app.mediaflow.core.SafeFetcher;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Adding a list: see what is in it, so the owner can say which hosts are theirs to use. */
@RestController
class ImportController {

    record ImportRequest(String url, boolean lan, String content) {}

    /**
     * @param location what to add as the source
     * @param lan      the list itself is served from the home network
     */
    record ImportResult(String location, Importer.Preview preview, boolean lan) {}

    private final MediaFlowProperties properties;
    private final AdminCredential credential;

    ImportController(MediaFlowProperties properties, AdminCredential credential) {
        this.properties = properties;
        this.credential = credential;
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
