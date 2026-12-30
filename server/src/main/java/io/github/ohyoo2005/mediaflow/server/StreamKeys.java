package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.Ids;
import io.github.ohyoo2005.mediaflow.core.IptvEngine;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Names a published stream in a URL without revealing its address. */
@Component
class StreamKeys {

    private final IptvEngine engine;
    private final MediaFlowProperties properties;

    StreamKeys(IptvEngine engine, MediaFlowProperties properties) {
        this.engine = engine;
        this.properties = properties;
    }

    /** Unguessable when a playlist token is set, so segment requests need no query string. */
    String of(IptvEngine.Stream stream) {
        return Ids.of(properties.playlistToken() + "\n" + stream.url());
    }

    /** Only what is published and authorized right now. */
    Optional<IptvEngine.Stream> find(String key) {
        return engine.streams().stream().filter(s -> of(s).equals(key)).findFirst();
    }

    /** Empty, or the query that lets a player through when a playlist token is set. */
    String tokenQuery() {
        return properties.playlistToken().isEmpty() ? "" : "?token=" + properties.playlistToken();
    }
}
