package io.github.ohyoo2005.mediaflow.server;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Management endpoints need the admin token (loopback only when none is configured).
 * Playlists and the guide need the playlist token when one is configured.
 */
@Component
public class AccessFilter extends OncePerRequestFilter {

    private final String adminToken;
    private final String playlistToken;

    AccessFilter(MediaFlowProperties properties) {
        this.adminToken = properties.adminToken();
        this.playlistToken = properties.playlistToken();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        // the servlet path is decoded and normalized by the container, unlike the raw request URI
        String path = request.getServletPath() + (request.getPathInfo() == null ? "" : request.getPathInfo());
        if (isManagement(path)) {
            boolean allowed = adminToken.isEmpty()
                    ? InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()
                    : matches(request.getHeader("Authorization"), "Bearer " + adminToken);
            if (!allowed) {
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
        } else if (isPlaylist(path) && !playlistToken.isEmpty()
                && !matches(request.getParameter("token"), playlistToken)) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean isManagement(String path) {
        if (path.equals("/actuator/health") || path.startsWith("/actuator/health/")) return false;
        return path.startsWith("/api/") || path.startsWith("/actuator");
    }

    private static boolean isPlaylist(String path) {
        return path.startsWith("/playlist.") || path.startsWith("/epg.") || path.startsWith("/logos/");
    }

    private static boolean matches(String actual, String expected) {
        return actual != null && MessageDigest.isEqual(
                actual.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
    }
}
