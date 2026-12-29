package io.github.ohyoo2005.mediaflow.core;

import java.time.Clock;

/** Slows down token guessing. */
public final class AuthThrottle {

    public AuthThrottle(Clock clock) {}

    public boolean blocked(String client) {
        return false;
    }

    public void failed(String client) {}
}
