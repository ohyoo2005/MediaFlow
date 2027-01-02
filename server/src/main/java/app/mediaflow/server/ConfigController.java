package app.mediaflow.server;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import app.mediaflow.core.DeviceRegistry;
import app.mediaflow.core.ChannelCatalog;
import app.mediaflow.core.AdminCredential;
import app.mediaflow.core.AuditLog;
import app.mediaflow.core.AuthorizationPolicy;
import app.mediaflow.core.ConfigService;
import app.mediaflow.core.IptvEngine;
import app.mediaflow.core.ManagedConfig;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Changing what may be played needs a configured token: without one, any web page open in a
 * browser on this machine could send the request.
 */
@RestController
public class ConfigController {

    record GrantDto(String id, String host, String pathPrefix, String basis, LocalDate validUntil, Boolean lan) {}

    record SourceDto(String id, String location, String userAgent, Boolean follow) {}

    record Rename(String from, String to) {}

    record ChannelDto(String group, String name, List<String> aliases) {}

    record ConfigDto(Long revision, List<GrantDto> grants, List<SourceDto> sources, List<ChannelDto> channels) {}

    /** Ids and names only: addresses in the configuration file may carry secrets. */
    record FileView(List<String> grants, List<String> sources, List<String> channels) {}

    record ConfigView(long revision, List<GrantDto> grants, List<SourceDto> sources, List<ChannelDto> channels,
                      String status, FileView file) {}

    private final ConfigService config;
    private final AuditLog audit;
    private final MediaFlowProperties properties;
    private final AdminCredential credential;

    private final ChannelCatalog catalog;
    private final DeviceRegistry devices;

    ConfigController(ConfigService config, AuditLog audit, MediaFlowProperties properties, AdminCredential credential,
                     ChannelCatalog catalog, DeviceRegistry devices) {
        this.catalog = catalog;
        this.devices = devices;
        this.config = config;
        this.audit = audit;
        this.properties = properties;
        this.credential = credential;
    }

    @GetMapping("/api/v1/config")
    ConfigView get() {
        requireToken();
        return view(config.current());
    }

    @PutMapping("/api/v1/config")
    ConfigView put(@RequestBody ConfigDto body, HttpServletRequest request) throws IOException {
        requireToken();
        // a missing list would silently delete everything in it
        if (body.revision() == null || body.grants() == null || body.sources() == null || body.channels() == null) {
            throw new IllegalArgumentException("revision, grants, sources and channels are all required");
        }
        var proposed = new ManagedConfig(body.revision(),
                body.grants().stream().map(g -> new AuthorizationPolicy.Grant(g.id(), g.host(),
                        g.pathPrefix() == null || g.pathPrefix().isEmpty() ? null : g.pathPrefix(), g.basis(),
                        g.validUntil(), Boolean.TRUE.equals(g.lan()))).toList(),
                body.sources().stream().map(s -> new IptvEngine.Source(s.id(), s.location(),
                        s.userAgent() == null ? "" : s.userAgent(), Boolean.TRUE.equals(s.follow()))).toList(),
                body.channels().stream().map(c -> new ManagedConfig.Channel(c.group(), c.name(),
                        c.aliases() == null ? List.of() : c.aliases())).toList());
        return view(config.update(proposed, request.getRemoteAddr()));
    }

    /** The channels that removing this source would remove with it. */
    @GetMapping("/api/v1/sources/{id}/channels")
    List<String> exclusive(@PathVariable String id) {
        requireToken();
        return config.exclusiveTo(id);
    }

    /** Every group there is, including those of the configuration file, in list order. */
    @GetMapping("/api/v1/groups")
    List<String> groups() {
        requireToken();
        return catalog.all().stream().map(ChannelCatalog.Channel::group).distinct().toList();
    }

    @PostMapping("/api/v1/groups/rename")
    ConfigView rename(@RequestBody Rename body, HttpServletRequest request) throws IOException {
        requireToken();
        if (body.from() == null || body.to() == null) throw new IllegalArgumentException("from and to are required");
        var next = config.renameGroup(body.from(), body.to().strip(), request.getRemoteAddr());
        devices.renameGroup(body.from(), body.to().strip());
        return view(next);
    }

    @GetMapping("/api/v1/audit")
    ResponseEntity<List<AuditLog.Change>> audit(@RequestParam(defaultValue = "50") int limit) {
        requireToken();
        if (limit < 1 || limit > 200) return ResponseEntity.badRequest().build();
        return ResponseEntity.ok(audit.recent(limit));
    }

    private void requireToken() {
        if (!credential.enabled()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "set mediaflow.admin-token to manage settings");
        }
    }

    private ConfigView view(ManagedConfig current) {
        var file = new FileView(properties.grants().stream().map(MediaFlowProperties.GrantConfig::id).toList(),
                properties.sources().stream().map(MediaFlowProperties.SourceConfig::id).toList(),
                properties.channels().stream().flatMap(g -> g.items().stream())
                        .map(MediaFlowProperties.ChannelConfig::name).toList());
        return new ConfigView(current.revision(),
                current.grants().stream().map(g -> new GrantDto(g.id(), g.host(), g.pathPrefix(), g.basis(),
                        g.validUntil(), g.lan())).toList(),
                current.sources().stream().map(s -> new SourceDto(s.id(), s.location(), s.userAgent(), s.follow()))
                        .toList(),
                current.channels().stream().map(c -> new ChannelDto(c.group(), c.name(), c.aliases())).toList(),
                config.status().name(), file);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
    }

    @ExceptionHandler(ConfigService.Stale.class)
    ResponseEntity<Map<String, String>> stale() {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "the configuration was changed by someone else; reload it"));
    }

    @ExceptionHandler(IOException.class)
    ResponseEntity<Map<String, String>> notSaved() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "could not be saved; nothing was changed"));
    }
}
