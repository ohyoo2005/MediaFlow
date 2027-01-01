package app.mediaflow.server;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** What is known about a request that came in through a device link. */
final class DeviceLink {

    static final String PREFIX = "/sub/";
    /** Request attribute holding the verified {@code DeviceRegistry.Device}. */
    static final String DEVICE = "mediaflow.device";

    private DeviceLink() {}

    static boolean linked(HttpServletRequest request) {
        return request.getAttribute(DEVICE) != null;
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
