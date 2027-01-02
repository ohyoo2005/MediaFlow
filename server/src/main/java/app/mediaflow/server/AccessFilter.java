package app.mediaflow.server;

import app.mediaflow.core.AdminCredential;
import app.mediaflow.core.AuthThrottle;
import app.mediaflow.core.DeviceRegistry;
import app.mediaflow.core.MediaAccess;
import app.mediaflow.core.Networks;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Management endpoints need the admin password or token (loopback only when there is none). The generated
 * initial password only reaches what is needed to replace it.
 * Playlists and streams are for device links, the playlist token or the private network, as
 * {@link MediaAccess} decides. A monitoring device may read the state and nothing else.
 */
@Component
public class AccessFilter extends OncePerRequestFilter {

    private static final String PLAYER_CSP = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "connect-src 'self'; img-src 'self' data: https:; media-src 'self' blob:; worker-src 'self' blob:; "
            + "base-uri 'none'; form-action 'none'; frame-ancestors 'none'";
    private static final int UPLOAD_LIMIT = 6 * 1024 * 1024;
    /** Thousands of grants, sources and channels. */
    private static final int CONFIG_LIMIT = 8 * 1024 * 1024;

    private final AdminCredential credential;
    private final String playlistToken;

    private static final int BODY_LIMIT = 1024 * 1024;
    private static final String BEARER = "Bearer ";
    /** 428 Precondition Required: the page answers it with the change-password form. */
    private static final int PASSWORD_MUST_CHANGE = 428;
    private static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "connect-src 'self'; img-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

    private static final int PAIR_LIMIT = 1024;
    private static final Set<String> MONITORED = Set.of("/api/v1/status", "/api/v1/health/report",
            "/api/v1/runs", "/api/v1/sources/status", "/api/v1/missing");

    private final AuthThrottle throttle;
    private final DeviceRegistry devices;

    AccessFilter(MediaFlowProperties properties, AdminCredential credential, DeviceRegistry devices, Clock clock) {
        this.devices = devices;
        this.throttle = new AuthThrottle(clock);
        this.credential = credential;
        this.playlistToken = properties.playlistToken();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // the servlet path is decoded and normalized by the container, unlike the raw request URI
        String path = request.getServletPath() + (request.getPathInfo() == null ? "" : request.getPathInfo());
        // only ever over TLS (also behind a proxy that says so); 30 days keeps a mistake recoverable
        if (request.isSecure()) response.setHeader("Strict-Transport-Security", "max-age=2592000");
        boolean player = path.equals("/player") || path.startsWith("/player/");
        if (player || path.equals("/admin") || path.startsWith("/admin/") || path.equals("/openapi.yaml")) {
            response.setHeader("Content-Security-Policy", player ? PLAYER_CSP : CSP);
            response.setHeader("X-Content-Type-Options", "nosniff");
            response.setHeader("Referrer-Policy", "no-referrer");
        }
        int refused = 0;
        if (path.equals(DeviceFilter.PAIR) && request.getMethod().equals("POST")) {
            refused = oversized(request, PAIR_LIMIT);
        } else if (isManagement(path)) {
            refused = refusal(request, path);
            boolean upload = request.getMethod().equals("POST") && path.startsWith("/api/v1/import/");
            int limit = upload ? UPLOAD_LIMIT : path.equals("/api/v1/config") ? CONFIG_LIMIT : BODY_LIMIT;
            boolean bounded = upload || request.getMethod().equals("PUT")
                    || (path.startsWith("/api/v1/devices") || path.startsWith("/api/v1/groups"))
                            && request.getMethod().equals("POST")
                    && !path.endsWith("/reset");
            if (refused == 0 && bounded) refused = oversized(request, limit);
        } else if (isPlaylist(path) || isStream(path)) {
            var client = InetAddress.getByName(request.getRemoteAddr());
            refused = MediaAccess.decide(isPlaylist(path), DeviceLink.linked(request), !playlistToken.isEmpty(),
                    matches(request.getParameter("token"), playlistToken), Networks.isPrivate(client),
                    DeviceLink.fromThisMachine(request), devices.requirePairing());
        }
        if (refused != 0) {
            if (refused == 429) response.setHeader("Retry-After", "60");
            response.sendError(refused);
            return;
        }
        chain.doFilter(request, response);
    }

    /** An undeclared length could be of any size. */
    private static int oversized(HttpServletRequest request, int limit) {
        long length = request.getContentLengthLong();
        return length < 0 || length > limit ? HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE : 0;
    }

    /** @return the status to answer with, or 0 to let the request through */
    private int refusal(HttpServletRequest request, String path) throws IOException {
        if (!credential.enabled()) {
            return DeviceLink.fromThisMachine(request) ? 0 : HttpServletResponse.SC_UNAUTHORIZED;
        }
        String client = request.getRemoteAddr();
        String header = request.getHeader("Authorization");
        // a genuine device token is never a password guess, whatever it asks for
        var device = header != null && header.startsWith(BEARER)
                ? devices.verify(header.substring(BEARER.length())) : Optional.<DeviceRegistry.Device>empty();
        if (device.isPresent()) {
            return monitors(request, path, device.get()) ? 0 : HttpServletResponse.SC_UNAUTHORIZED;
        }
        if (throttle.blocked(client)) return 429;
        if (header != null && header.startsWith(BEARER) && credential.matches(header.substring(BEARER.length()))) {
            return credential.initialPassword().isPresent() && !neededToReplaceIt(request.getMethod(), path)
                    ? PASSWORD_MUST_CHANGE : 0;
        }
        if (header != null) throttle.failed(client);
        return HttpServletResponse.SC_UNAUTHORIZED;
    }

    private static boolean monitors(HttpServletRequest request, String path, DeviceRegistry.Device device)
            throws IOException {
        boolean readable = request.getMethod().equals("GET")
                && (MONITORED.contains(path) || path.startsWith("/api/v1/runs/"));
        boolean protectedPath = request.isSecure()
                || Networks.isPrivate(InetAddress.getByName(request.getRemoteAddr()));
        return readable && protectedPath && device.scope() == DeviceRegistry.Scope.MONITOR;
    }

    private static boolean neededToReplaceIt(String method, String path) {
        return (method.equals("GET") && path.equals("/api/v1/system"))
                || (method.equals("POST") && path.equals("/api/v1/system/password"));
    }

    private static boolean isManagement(String path) {
        if (path.equals("/actuator/health") || path.startsWith("/actuator/health/")) return false;
        return path.startsWith("/api/") || path.startsWith("/actuator");
    }

    private static boolean isPlaylist(String path) {
        return path.startsWith("/playlist.") || path.startsWith("/epg.") || path.startsWith("/logos/")
                || path.startsWith("/player/playlist.") || path.startsWith("/live/");
    }

    /** Addresses that carry their own unguessable key. */
    private static boolean isStream(String path) {
        return path.startsWith("/play/") || path.startsWith("/hls/");
    }

    private static boolean matches(String actual, String expected) {
        return actual != null && MessageDigest.isEqual(
                actual.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
    }
}
