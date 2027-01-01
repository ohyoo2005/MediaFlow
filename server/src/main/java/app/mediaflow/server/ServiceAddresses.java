package app.mediaflow.server;

import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.stereotype.Component;

/** Where other devices can reach this service. */
@Component
class ServiceAddresses {

    private final MediaFlowProperties properties;
    private final RuntimeSettings settings;
    private final PrimaryConnector primary;

    ServiceAddresses(MediaFlowProperties properties, RuntimeSettings settings, PrimaryConnector primary) {
        this.properties = properties;
        this.settings = settings;
        this.primary = primary;
    }

    /** The public address if one is set up, else the LAN ones; without a trailing slash. */
    List<String> bases() throws SocketException {
        if (!properties.publicUrl().isBlank()) return List.of(properties.publicUrl().replaceAll("/+$", ""));
        var current = settings.current();
        if (current.https() && !current.domain().isEmpty()) {
            int port = properties.httpsPort();
            return List.of("https://" + current.domain() + (port == 443 ? "" : ":" + port));
        }
        return lan().stream().map(a -> "http://" + a + ":" + primary.get().getLocalPort()).toList();
    }

    List<String> lan() throws SocketException {
        var found = new ArrayList<String>();
        for (var network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!network.isUp() || network.isLoopback() || network.isVirtual()) continue;
            for (var address : Collections.list(network.getInetAddresses())) {
                if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                    found.add(address.getHostAddress());
                }
            }
        }
        return found;
    }
}
