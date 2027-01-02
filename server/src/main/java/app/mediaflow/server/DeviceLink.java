package app.mediaflow.server;

import app.mediaflow.core.DeviceRegistry.Device;
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** What is known about a request that came in through a device link. */
final class DeviceLink {

    static final String PREFIX = "/sub/";
    /** Request attribute holding the verified {@code DeviceRegistry.Device}. */
    static final String DEVICE = "mediaflow.device";

    private DeviceLink() {}

    /**
     * Typed on this machine itself. A proxy on the same host also connects over loopback, and one that is not
     * configured to pass the client address must not make the whole internet look local.
     */
    static boolean fromThisMachine(HttpServletRequest request) throws UnknownHostException {
        return InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()
                && request.getHeader("X-Forwarded-For") == null && request.getHeader("Forwarded") == null;
    }

    static boolean linked(HttpServletRequest request) {
        return request.getAttribute(DEVICE) != null;
    }

    /** Whether the device asking may watch this channel group; anyone not coming through a link may. */
    static boolean allows(HttpServletRequest request, String group) {
        return !(request.getAttribute(DEVICE) instanceof Device device) || device.allows(group);
    }

    static boolean allows(String group) {
        return !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
                || allows(attributes.getRequest(), group);
    }

    /** False outside a request. */
    static boolean current() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                && linked(attributes.getRequest());
    }

    /** The context path, which for a linked request includes the link itself. */
    static String contextPath() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                ? attributes.getRequest().getContextPath() : "";
    }
}
