package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.AuthThrottle;
import io.github.ohyoo2005.mediaflow.core.Networks;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Management endpoints need the admin token (loopback only when none is configured).
 * Playlists and the guide need the playlist token when one is configured;
 * without one, they are served to private networks only.
 */
@Component
public class AccessFilter extends OncePerRequestFilter {

    private static final String PLAYER_CSP = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "connect-src 'self'; img-src 'self' data: https:; media-src 'self' blob:; worker-src 'self' blob:; "
            + "base-uri 'none'; form-action 'none'; frame-ancestors 'none'";
    private static final int UPLOAD_LIMIT = 6 * 1024 * 1024;

    private final AdminToken adminToken;
    private final String playlistToken;

    private static final int BODY_LIMIT = 1024 * 1024;
    private static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "connect-src 'self'; img-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'";

    private final AuthThrottle throttle;

    AccessFilter(MediaFlowProperties properties, AdminToken token, Clock clock) {
        this.throttle = new AuthThrottle(clock);
        this.adminToken = token;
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
        if (isManagement(path)) {
            int refusal = refusal(request);
            if (refusal != 0) {
                response.sendError(refusal);
                return;
            }
            boolean upload = request.getMethod().equals("POST") && path.startsWith("/api/v1/import/");
            if (request.getMethod().equals("PUT") || upload) {
                // an undeclared length could be of any size
                long length = request.getContentLengthLong();
                if (length < 0 || length > (upload ? UPLOAD_LIMIT : BODY_LIMIT)) {
                    response.sendError(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
                    return;
                }
            }
        } else if (isPlaylist(path) && !playlistToken.isEmpty()
                && !matches(request.getParameter("token"), playlistToken)) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        } else if (playlistToken.isEmpty() && (isPlaylist(path) || isStream(path))
                && !Networks.isPrivate(InetAddress.getByName(request.getRemoteAddr()))) {
            // without a token nothing is given to the internet, however the port became reachable
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        chain.doFilter(request, response);
    }

    /** @return the status to answer with, or 0 to let the request through */
    private int refusal(HttpServletRequest request) throws IOException {
        String expected = adminToken.value();
        if (expected.isEmpty()) {
            return InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()
                    ? 0 : HttpServletResponse.SC_UNAUTHORIZED;
        }
        String client = request.getRemoteAddr();
        if (throttle.blocked(client)) return 429;
        String header = request.getHeader("Authorization");
        if (matches(header, "Bearer " + expected)) return 0;
        if (header != null) throttle.failed(client);
        return HttpServletResponse.SC_UNAUTHORIZED;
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
