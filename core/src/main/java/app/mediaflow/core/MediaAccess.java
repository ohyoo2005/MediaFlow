package app.mediaflow.core;

/** Who is given playlists and streams. */
public final class MediaAccess {

    private MediaAccess() {}

    /**
     * @param playlist a list, guide or channel address; false for a stream address, which carries its own key
     * @param linked the request came through a valid device link
     * @param tokenSet a static playlist token is configured
     * @return 0 to let the request through, else the status to answer with
     */
    public static int decide(boolean playlist, boolean linked, boolean tokenSet, boolean tokenMatches,
                             boolean privateClient, boolean loopback, boolean pairingRequired) {
        if (linked) return 0;
        // a configured token is a credential of its own: checked before any exemption, honoured when closed.
        // Stream addresses are derived from it, so knowing one is knowing what only its holder was given.
        if (tokenSet) return !playlist || tokenMatches ? 0 : 401;
        if (pairingRequired) return loopback ? 0 : 401;
        // without any credential nothing is given to the internet, however the port became reachable
        return privateClient ? 0 : 403;
    }
}
