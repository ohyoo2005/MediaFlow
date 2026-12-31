package io.github.ohyoo2005.mediaflow.server;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Answers ACME challenges and moves plain HTTP to HTTPS once a certificate is in use. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class HttpsFilter extends OncePerRequestFilter {

    private static final String CHALLENGE = "/.well-known/acme-challenge/";

    private final HttpsService https;
    private final RuntimeSettings settings;
    private final MediaFlowProperties properties;

    HttpsFilter(HttpsService https, RuntimeSettings settings, MediaFlowProperties properties) {
        this.https = https;
        this.settings = settings;
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path.startsWith(CHALLENGE)) {
            String answer = https.challengeAnswer(path.substring(CHALLENGE.length()));
            if (answer == null) {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
            response.setContentType("application/octet-stream");
            response.getWriter().write(answer);
            return;
        }
        boolean onChallengePort = https.isChallengePort(request.getLocalPort());
        boolean redirect = !request.isSecure() && https.active() && properties.redirectHttp()
                // the machine itself keeps plain HTTP, so a certificate problem can never lock the owner out
                && !InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress();
        if (redirect) {
            String query = request.getQueryString();
            int port = properties.httpsPort();
            response.setStatus(308);
            String authority = settings.current().domain() + (port == 443 ? "" : ":" + port);
            // the slash is written here, so nothing from the request can extend the host name
            response.setHeader("Location", "https://" + authority + "/" + path.substring(1)
                    + (query == null ? "" : "?" + query));
        } else if (onChallengePort) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND); // that port serves challenges only
        } else {
            chain.doFilter(request, response);
        }
    }
}
