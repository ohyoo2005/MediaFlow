package app.mediaflow.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.HashSet;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The devices that were given a link. A ticket is the device id signed with a key only this installation
 * has, so the file holds nothing that would let a reader in.
 */
public final class DeviceRegistry {

    public static final int LIMIT = 50;
    private static final int NAME_LIMIT = 40;
    private static final int KEY_BYTES = 32;
    private static final String SETTING = "require-pairing";
    private static final SecureRandom RANDOM = new SecureRandom();

    public enum Scope { PLAY, MONITOR }

    /** There is deliberately no link that lasts for ever. */
    public enum Validity {
        DAY(1, false), WEEK(7, false), YEAR(365, false),
        /** Lapses only after this long without being used. */
        ONGOING(90, true);

        private final Duration length;
        private final boolean sliding;

        Validity(int days, boolean sliding) {
            this.length = Duration.ofDays(days);
            this.sliding = sliding;
        }
    }

    /** @param groups the channel groups this device may watch; empty for all of them */
    public record Device(String id, String name, Scope scope, Validity validity, Instant created,
                         Instant expires, LocalDate lastSeen, List<String> groups) {
        public boolean allows(String group) {
            return groups.isEmpty() || groups.contains(group);
        }
    }

    public record Issued(Device device, String ticket) {}

    private record Entry(Device device, int generation) {}

    private final Path file;
    /** Restricted devices, where versions that cannot restrict never look: to them the link is unknown. */
    private final Path restrictedFile;
    private Set<String> restrictedOnDisk = Set.of();
    private final Clock clock;
    private final SecretKeySpec key;
    private Map<String, Entry> entries = new LinkedHashMap<>();
    private boolean requirePairing;
    private boolean damaged;

    public DeviceRegistry(Path data, Clock clock) throws IOException {
        this.clock = clock;
        this.file = data.resolve("devices.txt");
        this.restrictedFile = data.resolve("devices-restricted.txt");
        this.key = new SecretKeySpec(loadKey(data.resolve("device.key")), "HmacSHA256");
        load();
    }

    private byte[] loadKey(Path path) throws IOException {
        if (Files.exists(path)) {
            try {
                byte[] stored = Base64.getDecoder().decode(String.join("", AtomicFiles.readLenient(path)).strip());
                if (stored.length == KEY_BYTES) return stored;
            } catch (IllegalArgumentException ignored) {
                // replaced below
            }
            damaged = true;
        }
        var fresh = new byte[KEY_BYTES];
        RANDOM.nextBytes(fresh);
        AtomicFiles.writePrivate(path, Base64.getEncoder().encodeToString(fresh));
        return fresh;
    }

    private void load() throws IOException {
        boolean broken = false;
        boolean inline = false;
        boolean present = Files.exists(file);
        boolean settingRead = false;
        if (present) {
            for (String line : AtomicFiles.readLenient(file)) {
                var p = line.split("\t", -1);
                if (p.length == 2 && p[0].equals(SETTING)) {
                    requirePairing = Boolean.parseBoolean(p[1]);
                    settingRead = true;
                } else {
                    var entry = parse(p);
                    entry.ifPresent(e -> entries.put(e.device().id(), e));
                    broken |= entry.isEmpty();
                    inline |= p[0].equals("r");
                }
            }
            broken |= !settingRead;
            if (broken) keepEvidence(file);
        }
        var restricted = new HashSet<String>();
        if (Files.exists(restrictedFile)) {
            boolean unreadable = false;
            for (String line : AtomicFiles.readLenient(restrictedFile)) {
                var entry = parse(line.split("\t", -1)).filter(e -> !e.device().groups().isEmpty());
                // the restricted record wins: after an interrupted change, less access rather than more
                entry.ifPresent(e -> {
                    entries.put(e.device().id(), e);
                    restricted.add(e.device().id());
                });
                unreadable |= entry.isEmpty();
            }
            if (unreadable) keepEvidence(restrictedFile);
            broken |= unreadable;
        }
        restrictedOnDisk = restricted;
        if (broken) {
            // what cannot be read might have been a revocation or the switch: stay closed, keep the evidence
            damaged = true;
            requirePairing = true;
        }
        // an older layout is converted at once, so that going back is possible from now on
        if (broken || inline) save(entries, requirePairing);
    }

    private static void keepEvidence(Path path) throws IOException {
        Files.copy(path, path.resolveSibling(path.getFileName() + ".damaged"), StandardCopyOption.REPLACE_EXISTING);
    }

    private static Optional<Entry> parse(String[] p) {
        // a restricted device has its own tag: losing its groups must never turn into access to everything
        boolean all = p.length == 9 && p[0].equals("d");
        if (!all && !(p.length > 9 && p[0].equals("r"))) return Optional.empty();
        try {
            return Optional.of(new Entry(new Device(p[1], p[8], Scope.valueOf(p[3]), Validity.valueOf(p[4]),
                    Instant.parse(p[5]), Instant.parse(p[6]), p[7].isEmpty() ? null : LocalDate.parse(p[7]), groups(List.of(p).subList(9, p.length))),
                    Integer.parseInt(p[2])));
        } catch (IllegalArgumentException | DateTimeParseException e) {
            return Optional.empty();
        }
    }

    private void save(Map<String, Entry> next, boolean closed) throws IOException {
        var open = new StringBuilder(SETTING).append('\t').append(closed).append('\n');
        var restricted = new StringBuilder();
        var ids = new HashSet<String>();
        for (var entry : next.values()) {
            var d = entry.device();
            boolean limited = !d.groups().isEmpty();
            var out = limited ? restricted : open;
            if (limited) ids.add(d.id());
            out.append(String.join("\t", limited ? "r" : "d", d.id(),
                    Integer.toString(entry.generation()), d.scope().name(), d.validity().name(),
                    d.created().toString(), d.expires().toString(),
                    d.lastSeen() == null ? "" : d.lastSeen().toString(), d.name()));
            d.groups().forEach(group -> out.append('\t').append(group));
            out.append('\n');
        }
        boolean writeRestricted = !ids.isEmpty() || Files.exists(restrictedFile);
        // a newly restricted device is recorded as such before it leaves the open list; a freed one after
        boolean first = !restrictedOnDisk.containsAll(ids);
        if (writeRestricted && first) AtomicFiles.writePrivate(restrictedFile, restricted.toString());
        AtomicFiles.writePrivate(file, open.toString());
        if (writeRestricted && !first) AtomicFiles.writePrivate(restrictedFile, restricted.toString());
        restrictedOnDisk = ids;
    }

    /** One line, printable, short. */
    static String cleanName(String name) {
        String clean = name == null ? "" : name.replaceAll("[\\p{Cntrl}\\p{Cf}\\s]+", " ").strip();
        if (clean.isEmpty() || clean.length() > NAME_LIMIT) {
            throw new IllegalArgumentException("a device name has 1 to " + NAME_LIMIT + " characters");
        }
        return clean;
    }

    private static final int GROUP_LIMIT = 200;

    private static List<String> groups(List<String> wanted) {
        var clean = wanted == null ? List.<String>of() : wanted.stream().distinct().toList();
        if (clean.size() > GROUP_LIMIT || clean.stream().anyMatch(g -> g == null || g.isBlank() || g.length() > 128
                || g.chars().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException("invalid channel groups");
        }
        return clean;
    }

    public Issued create(String name, Scope scope, Validity validity) throws IOException {
        return create(name, scope, validity, List.of());
    }

    public synchronized Issued create(String name, Scope scope, Validity validity, List<String> allowed)
            throws IOException {
        String clean = cleanName(name);
        var next = new LinkedHashMap<>(entries);
        Instant now = clock.instant();
        if (next.size() >= LIMIT) next.values().removeIf(e -> expired(e.device(), now));
        if (next.size() >= LIMIT) throw new IllegalArgumentException("at most " + LIMIT + " devices");
        var bytes = new byte[8];
        RANDOM.nextBytes(bytes);
        var device = new Device(HexFormat.of().formatHex(bytes), clean, scope, validity, now,
                now.plus(validity.length), null, groups(allowed));
        var entry = new Entry(device, 1);
        next.put(device.id(), entry);
        commit(next);
        return new Issued(device, sign(entry));
    }

    /** The same link again, for showing it a second time. */
    public synchronized Optional<Issued> issued(String id) {
        return Optional.ofNullable(entries.get(id)).map(e -> new Issued(e.device(), sign(e)));
    }

    /** A new link; the old one stops working. Also how an expired device is let back in. */
    public synchronized Optional<Issued> reset(String id) throws IOException {
        var old = entries.get(id);
        if (old == null) return Optional.empty();
        var d = old.device();
        var entry = new Entry(new Device(d.id(), d.name(), d.scope(), d.validity(), d.created(),
                clock.instant().plus(d.validity().length), d.lastSeen(), d.groups()), old.generation() + 1);
        var next = new LinkedHashMap<>(entries);
        next.put(id, entry);
        commit(next);
        return Optional.of(new Issued(entry.device(), sign(entry)));
    }

    /** Changes what a device may watch; its link stays as it is. */
    public synchronized boolean restrict(String id, List<String> allowed) throws IOException {
        var old = entries.get(id);
        if (old == null) return false;
        var next = new LinkedHashMap<>(entries);
        next.put(id, regrouped(old, groups(allowed)));
        commit(next);
        return true;
    }

    /** Keeps restrictions pointing at a group after it was renamed. */
    public synchronized void renameGroup(String from, String to) throws IOException {
        var next = new LinkedHashMap<>(entries);
        next.replaceAll((id, e) -> e.device().groups().contains(from)
                ? regrouped(e, groups(e.device().groups().stream().map(g -> g.equals(from) ? to : g).toList())) : e);
        if (!next.equals(entries)) commit(next);
    }

    private static Entry regrouped(Entry entry, List<String> groups) {
        var d = entry.device();
        return new Entry(new Device(d.id(), d.name(), d.scope(), d.validity(), d.created(), d.expires(),
                d.lastSeen(), groups), entry.generation());
    }

    public synchronized boolean revoke(String id) throws IOException {
        if (!entries.containsKey(id)) return false;
        var next = new LinkedHashMap<>(entries);
        next.remove(id);
        commit(next);
        return true;
    }

    private void commit(Map<String, Entry> next) throws IOException {
        save(next, requirePairing);
        entries = next;
    }

    /** @return the device, if the ticket is genuine and still valid; records the day it was used */
    public synchronized Optional<Device> verify(String ticket) {
        if (ticket == null) return Optional.empty();
        int dot = ticket.indexOf('.');
        if (dot < 1) return Optional.empty();
        var entry = entries.get(ticket.substring(0, dot));
        Instant now = clock.instant();
        if (entry == null || expired(entry.device(), now) || !MessageDigest.isEqual(
                sign(entry).getBytes(StandardCharsets.UTF_8), ticket.getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        var d = entry.device();
        LocalDate today = LocalDate.ofInstant(now, ZoneId.systemDefault());
        if (today.equals(d.lastSeen())) return Optional.of(d);
        var seen = new Device(d.id(), d.name(), d.scope(), d.validity(), d.created(),
                d.validity().sliding ? now.plus(d.validity().length) : d.expires(), today, d.groups());
        entries.put(d.id(), new Entry(seen, entry.generation()));
        try {
            save(entries, requirePairing);
        } catch (IOException ignored) {
            // playing must not depend on the disk; the date is written with the next change
        }
        return Optional.of(seen);
    }

    public synchronized List<Device> list() {
        return entries.values().stream().map(Entry::device).toList();
    }

    /** Fixed-term devices that stop working within the given time. */
    public synchronized List<String> expiringWithin(Duration time) {
        Instant now = clock.instant();
        var names = new ArrayList<String>();
        for (var e : entries.values()) {
            var d = e.device();
            if (d.validity() == Validity.YEAR && !expired(d, now) && d.expires().isBefore(now.plus(time))) {
                names.add(d.name());
            }
        }
        return names;
    }

    public synchronized boolean requirePairing() {
        return requirePairing;
    }

    public synchronized void setRequirePairing(boolean required) throws IOException {
        Instant now = clock.instant();
        if (required && entries.values().stream().map(Entry::device)
                .noneMatch(d -> d.scope() == Scope.PLAY && !expired(d, now))) {
            throw new IllegalArgumentException("add a device before closing anonymous access");
        }
        save(entries, required);
        requirePairing = required;
    }

    public synchronized boolean damaged() {
        return damaged;
    }

    private static boolean expired(Device device, Instant now) {
        return !device.expires().isAfter(now);
    }

    private String sign(Entry entry) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            var d = entry.device();
            byte[] digest = mac.doFinal((d.id() + "|" + entry.generation() + "|" + d.scope())
                    .getBytes(StandardCharsets.UTF_8));
            return d.id() + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
