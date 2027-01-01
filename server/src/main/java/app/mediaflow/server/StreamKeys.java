package app.mediaflow.server;

import app.mediaflow.core.Ids;
import app.mediaflow.core.IptvEngine;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Names a published stream in a URL without revealing its address. */
@Component
class StreamKeys {

    private final Map<String, String> keys = new ConcurrentHashMap<>();
    private final IptvEngine engine;
    private final MediaFlowProperties properties;

    StreamKeys(IptvEngine engine, MediaFlowProperties properties) {
        this.engine = engine;
        this.properties = properties;
    }

    /** Unguessable when a playlist token is set, so segment requests need no query string. */
    String of(IptvEngine.Stream stream) {
        // thousands of streams are searched for every playlist request: hash each address once
        return keys.computeIfAbsent(stream.url(), url -> Ids.of(properties.playlistToken() + "\n" + url));
    }

    /** Only what is published and authorized right now. */
    Optional<IptvEngine.Stream> find(String key) {
        return engine.streams().stream().filter(s -> of(s).equals(key)).findFirst();
    }

    /**
     * Empty, or the query that lets a player through when a playlist token is set. A device link needs no
     * token, and must never carry the shared one: revoking the link would not take that back.
     */
    String tokenQuery() {
        return DeviceLink.current() || properties.playlistToken().isEmpty()
                ? "" : "?token=" + properties.playlistToken();
    }
}
