package io.github.ohyoo2005.mediaflow.core;

import java.net.Inet6Address;
import java.net.InetAddress;

/** Where a request comes from. */
public final class Networks {

    private Networks() {}

    /** This machine or a private network (RFC 1918, link-local, IPv6 unique local). */
    public static boolean isPrivate(InetAddress address) {
        if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()) return true;
        return address instanceof Inet6Address && (address.getAddress()[0] & 0xfe) == 0xfc;
    }
}
