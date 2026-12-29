package io.github.ohyoo2005.mediaflow.core;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Slows down token guessing: after too many failures a client waits out the window. */
public final class AuthThrottle {

    private static final int LIMIT = 10;
    private static final int CLIENTS = 1000;
    private static final Duration WINDOW = Duration.ofMinutes(1);

    private record Window(Instant start, int failures) {}

    private final Clock clock;
    private final Map<String, Window> clients = new LinkedHashMap<>();

    public AuthThrottle(Clock clock) {
        this.clock = clock;
    }

    public synchronized boolean blocked(String client) {
        var window = current(client);
        return window != null && window.failures() >= LIMIT;
    }

    public synchronized void failed(String client) {
        var window = current(client);
        if (window == null && clients.size() >= CLIENTS) clients.remove(clients.keySet().iterator().next());
        clients.put(client, window == null
                ? new Window(clock.instant(), 1) : new Window(window.start(), window.failures() + 1));
    }

    private Window current(String client) {
        var window = clients.get(client);
        if (window != null && clock.instant().isAfter(window.start().plus(WINDOW))) {
            clients.remove(client);
            return null;
        }
        return window;
    }
}
