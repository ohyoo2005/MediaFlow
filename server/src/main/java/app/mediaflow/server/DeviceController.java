package app.mediaflow.server;

import app.mediaflow.core.AuditLog;
import app.mediaflow.core.DeviceRegistry;
import app.mediaflow.core.DeviceRegistry.Device;
import app.mediaflow.core.DeviceRegistry.Scope;
import app.mediaflow.core.DeviceRegistry.Validity;
import app.mediaflow.core.Ids;
import app.mediaflow.core.IptvEngine;
import app.mediaflow.core.PairingCodes;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.SocketException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Devices and how they get in: managed by the owner, redeemed by the device. */
@RestController
class DeviceController {

    record Row(String id, String name, Scope scope, Validity validity, Instant created, Instant expires,
               LocalDate lastSeen, boolean expired, List<String> groups) {}

    record View(boolean requirePairing, List<Row> devices) {}

    record NewDevice(String name, Scope scope, Validity validity, List<String> groups) {}

    record Restriction(List<String> groups) {}

    /** @param links one map per address of this service */
    record Access(String id, String name, Instant expires, String token, List<Map<String, String>> links) {}

    record Code(String code, Instant expires) {}

    record Redeem(String code) {}

    record Settings(boolean requirePairing) {}

    /** What a client asks to stay in step: re-read the playlist when its version changes. */
    record Sync(String name, Instant expires, String playlist, String guide, String playlistVersion,
                int refreshSeconds) {}

    private static final int REFRESH_SECONDS = 900;
    private static final Logger log = LoggerFactory.getLogger(DeviceController.class);

    private final DeviceRegistry devices;
    private final PairingCodes codes;
    private final ServiceAddresses addresses;
    private final IptvEngine engine;
    private final AuditLog audit;
    private final Clock clock;

    DeviceController(DeviceRegistry devices, PairingCodes codes, ServiceAddresses addresses, IptvEngine engine,
                     AuditLog audit, Clock clock) {
        this.devices = devices;
        this.codes = codes;
        this.addresses = addresses;
        this.engine = engine;
        this.audit = audit;
        this.clock = clock;
    }

    @GetMapping("/api/v1/devices")
    View list() {
        Instant now = clock.instant();
        return new View(devices.requirePairing(), devices.list().stream().map(d -> new Row(d.id(), d.name(),
                d.scope(), d.validity(), d.created(), d.expires(), d.lastSeen(), !d.expires().isAfter(now),
                d.groups())).toList());
    }

    @PostMapping("/api/v1/devices")
    Access create(@RequestBody NewDevice wanted, HttpServletRequest request) throws IOException {
        var issued = devices.create(wanted.name(), required(wanted.scope()), required(wanted.validity()),
                wanted.groups());
        note(request, "device.create", issued.device());
        return access(issued);
    }

    /** A number to type on the device instead of a long address. */
    @PostMapping("/api/v1/devices/pairing")
    Code pairing(@RequestBody NewDevice wanted) {
        var offer = codes.offer(wanted.name(), required(wanted.scope()), required(wanted.validity()),
                wanted.groups());
        return new Code(offer.code(), offer.expires());
    }

    @GetMapping("/api/v1/devices/{id}/access")
    ResponseEntity<Access> show(@PathVariable String id) throws SocketException {
        var issued = devices.issued(id);
        if (issued.isEmpty()) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(access(issued.get()));
    }

    @PostMapping("/api/v1/devices/{id}/reset")
    ResponseEntity<Access> reset(@PathVariable String id, HttpServletRequest request) throws IOException {
        var issued = devices.reset(id);
        if (issued.isEmpty()) return ResponseEntity.notFound().build();
        note(request, "device.reset", issued.get().device());
        return ResponseEntity.ok(access(issued.get()));
    }

    /** What a device may watch; takes effect at once, its link stays. */
    @PutMapping("/api/v1/devices/{id}")
    ResponseEntity<View> restrict(@PathVariable String id, @RequestBody Restriction wanted,
                                  HttpServletRequest request) throws IOException {
        if (wanted.groups() == null) throw new IllegalArgumentException("groups is required; empty means all");
        if (!devices.restrict(id, wanted.groups())) return ResponseEntity.notFound().build();
        audit(request.getRemoteAddr(), "device.restrict",
                id + ": " + (wanted.groups().isEmpty() ? "all groups" : String.join(", ", wanted.groups())));
        return ResponseEntity.ok(list());
    }

    @DeleteMapping("/api/v1/devices/{id}")
    ResponseEntity<Void> revoke(@PathVariable String id, HttpServletRequest request) throws IOException {
        var device = devices.issued(id);
        if (device.isEmpty() || !devices.revoke(id)) return ResponseEntity.notFound().build();
        note(request, "device.revoke", device.get().device());
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/api/v1/devices/settings")
    View settings(@RequestBody Settings wanted, HttpServletRequest request) throws IOException {
        devices.setRequirePairing(wanted.requirePairing());
        audit(request.getRemoteAddr(), "device.require-pairing", Boolean.toString(wanted.requirePairing()));
        return list();
    }

    /** Open to anyone holding a code; {@code DeviceFilter} limits how often it can be tried. */
    @PostMapping(DeviceFilter.PAIR)
    ResponseEntity<Object> pair(@RequestBody Redeem redeem) throws IOException {
        var offer = codes.redeem(redeem.code());
        if (offer.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "the code is wrong, used or expired"));
        }
        var wanted = offer.get();
        var issued = devices.create(wanted.name(), wanted.scope(), wanted.validity(), wanted.groups());
        note("pairing", "device.pair", issued.device());
        return ResponseEntity.ok(access(issued));
    }

    @GetMapping("/device.json")
    ResponseEntity<Sync> sync(@RequestAttribute(name = DeviceLink.DEVICE, required = false) Device device,
                              HttpServletRequest request) {
        if (device == null) return ResponseEntity.notFound().build();
        String base = request.getContextPath();
        var published = new StringBuilder();
        engine.streams().stream().filter(s -> device.allows(s.group())).forEach(s -> published.append(s.channelId()).append(' ').append(s.url()).append('\n'));
        return ResponseEntity.ok(new Sync(device.name(), device.expires(), base + "/playlist.m3u",
                base + "/epg.xml", Ids.of(published.toString()), REFRESH_SECONDS));
    }

    /** Lets a client recognise the service and find out how to get in; says nothing about the installation. */
    @GetMapping("/.well-known/mediaflow.json")
    Map<String, Object> discovery() {
        var out = new LinkedHashMap<String, Object>();
        out.put("service", "mediaflow");
        out.put("api", "v1");
        out.put("pairing", DeviceFilter.PAIR);
        out.put("openapi", "/openapi.yaml");
        return out;
    }

    private Access access(DeviceRegistry.Issued issued) throws SocketException {
        var d = issued.device();
        var links = d.scope() == Scope.MONITOR ? List.<Map<String, String>>of()
                : addresses.bases().stream().map(base -> links(base + DeviceLink.PREFIX + issued.ticket())).toList();
        return new Access(d.id(), d.name(), d.expires(), issued.ticket(), links);
    }

    private static Map<String, String> links(String root) {
        var out = new LinkedHashMap<String, String>();
        out.put("playlist", root + "/playlist.m3u");
        out.put("player", root + "/player/index.html");
        out.put("guide", root + "/epg.xml");
        out.put("sync", root + "/device.json");
        return out;
    }

    private static <T> T required(T value) {
        if (value == null) throw new IllegalArgumentException("name, scope and validity are required");
        return value;
    }

    private void note(HttpServletRequest request, String action, Device device) {
        note(request.getRemoteAddr(), action, device);
    }

    private void note(String actor, String action, Device device) {
        audit(actor, action, device.name() + " (" + device.id() + ", " + device.scope() + ")");
    }

    /** The change is already saved: failing the request now would tell the caller that nothing happened. */
    private void audit(String actor, String action, String detail) {
        try {
            audit.record(actor, action, detail);
        } catch (IOException e) {
            log.warn("audit record not written for {}: {}", action, e.getMessage());
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> invalid(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
    }

    @ExceptionHandler(IOException.class)
    ResponseEntity<Map<String, String>> unsaved() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "could not be saved; nothing changed"));
    }
}
