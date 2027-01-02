package app.mediaflow.server;

import app.mediaflow.core.AuthThrottle;
import app.mediaflow.core.DeviceRegistry;
import app.mediaflow.core.Networks;
import app.mediaflow.core.RateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.time.Clock;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Limits how often a client may ask, and turns {@code /sub/{ticket}/x} into a request for {@code x} made
 * by a known device. The link counts as part of the context path, so every address built for the answer
 * stays behind it.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class DeviceFilter extends OncePerRequestFilter {

    static final String PAIR = "/api/v1/pair";

    private final DeviceRegistry devices;
    private final RateLimiter limiter;
    private final AuthThrottle throttle;

    DeviceFilter(DeviceRegistry devices, RateLimiter limiter, Clock clock) {
        this.devices = devices;
        this.limiter = limiter;
        this.throttle = new AuthThrottle(clock);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getServletPath() + (request.getPathInfo() == null ? "" : request.getPathInfo());
        String client = request.getRemoteAddr();
        var address = InetAddress.getByName(client);
        boolean secure = request.isSecure() || Networks.isPrivate(address);
        if (!path.startsWith(DeviceLink.PREFIX)) {
            if (path.equals(PAIR) && !secure) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN);
            } else if (!within(response, client, path, DeviceLink.fromThisMachine(request))) {
                return;
            } else {
                chain.doFilter(request, response);
            }
            return;
        }
        int slash = path.indexOf('/', DeviceLink.PREFIX.length());
        String ticket = slash < 0 ? "" : path.substring(DeviceLink.PREFIX.length(), slash);
        String inner = slash < 0 ? "" : path.substring(slash);
        // a link crosses the internet only under TLS: anyone who reads it can use it
        if (!secure) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        var device = devices.verify(ticket).filter(d -> d.scope() == DeviceRegistry.Scope.PLAY);
        // only failures are throttled: a revoked television must not lock out the others behind its address
        if (device.isEmpty()) {
            if (throttle.blocked(client)) {
                response.setHeader("Retry-After", "60");
                response.sendError(429);
                return;
            }
            throttle.failed(client);
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        if (!isMedia(inner)) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        if (!within(response, "device " + device.get().id(), inner, false)) return;
        request.setAttribute(DeviceLink.DEVICE, device.get());
        String context = request.getContextPath() + DeviceLink.PREFIX + ticket;
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override
            public String getContextPath() {
                return context;
            }

            @Override
            public String getServletPath() {
                return inner;
            }

            @Override
            public String getPathInfo() {
                return null;
            }
        }, response);
    }

    /** Only what a player needs; never the management interface. */
    private static boolean isMedia(String path) {
        return path.equals("/device.json") || path.startsWith("/playlist.") || path.startsWith("/epg.")
                || path.startsWith("/logos/") || path.startsWith("/live/") || path.startsWith("/play/")
                || path.startsWith("/hls/") || path.startsWith("/player/");
    }

    /** This machine is not limited (except for pairing): FFmpeg reads through it continuously. */
    private boolean within(HttpServletResponse response, String client, String path, boolean local)
            throws IOException {
        int limit;
        String kind;
        if (path.equals(PAIR)) {
            kind = "pair";
            limit = 5;
        } else if (local) {
            return true;
        } else if (path.startsWith("/api/")) {
            kind = "api";
            limit = 600;
        } else if (path.startsWith("/play/") || path.startsWith("/hls/") || path.startsWith("/live/")) {
            kind = "media";
            limit = 1200;
        } else if (path.startsWith("/logos/") || path.startsWith("/player/") && !path.endsWith(".m3u")) {
            kind = "asset";
            limit = 6000;
        } else {
            kind = "list";
            limit = 60;
        }
        long wait = limiter.acquire(kind + " " + client, limit);
        if (wait == 0) return true;
        response.setHeader("Retry-After", Long.toString(wait));
        response.sendError(429);
        return false;
    }
}
