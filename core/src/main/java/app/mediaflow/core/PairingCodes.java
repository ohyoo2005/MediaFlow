package app.mediaflow.core;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Short numbers that can be typed on a television remote; in memory, single use and soon gone. */
public final class PairingCodes {

    private static final Duration LIFETIME = Duration.ofMinutes(10);
    private static final int PENDING = 5;
    /** Far more than one address can try in a code's lifetime, far too few to find one of five in a million. */
    private static final int GUESSES = 100;
    private static final SecureRandom RANDOM = new SecureRandom();

    public record Offer(String code, String name, DeviceRegistry.Scope scope, DeviceRegistry.Validity validity,
                        List<String> groups, Instant expires) {}

    private final Clock clock;
    private final Map<String, Offer> pending = new LinkedHashMap<>();
    private int misses;

    public PairingCodes(Clock clock) {
        this.clock = clock;
    }

    public Offer offer(String name, DeviceRegistry.Scope scope, DeviceRegistry.Validity validity) {
        return offer(name, scope, validity, List.of());
    }

    public synchronized Offer offer(String name, DeviceRegistry.Scope scope, DeviceRegistry.Validity validity,
                                    List<String> groups) {
        String clean = DeviceRegistry.cleanName(name);
        if (pending.size() >= PENDING) pending.remove(pending.keySet().iterator().next());
        String code;
        do {
            code = "%06d".formatted(RANDOM.nextInt(1_000_000));
        } while (pending.containsKey(code));
        var offer = new Offer(code, clean, scope, validity,
                groups == null ? List.of() : List.copyOf(groups), clock.instant().plus(LIFETIME));
        pending.put(code, offer);
        misses = 0;
        return offer;
    }

    public synchronized Optional<Offer> redeem(String code) {
        var offer = code == null ? null : pending.remove(code);
        if (offer == null) {
            // a code space this small must not be searchable, from however many addresses
            if (++misses >= GUESSES) {
                pending.clear();
                misses = 0;
            }
            return Optional.empty();
        }
        return clock.instant().isBefore(offer.expires()) ? Optional.of(offer) : Optional.empty();
    }
}
