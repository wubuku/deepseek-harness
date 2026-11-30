package org.dddml.scenemill.agentpoc.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * Authenticates `/internal/v1/persistence/**` calls from the headless DSH Worker.
 * Supports zero-downtime dual-secret rotation (current + previous secret) using
 * constant-time comparison to prevent timing side-channels.
 */
public class InternalAuthFilter extends OncePerRequestFilter {

    private final String currentSecret;
    private final String previousSecret;

    public InternalAuthFilter(String currentSecret, String previousSecret) {
        this.currentSecret = currentSecret;
        this.previousSecret = previousSecret;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/internal/v1/persistence/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String provided = req.getHeader("X-Internal-Worker-Secret");
        if (matches(provided, currentSecret) || matches(provided, previousSecret)) {
            var auth = new UsernamePasswordAuthenticationToken(
                    "dsh-worker",
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_INTERNAL_WORKER"))
            );
            SecurityContextHolder.getContext().setAuthentication(auth);
        }
        chain.doFilter(req, res);
    }

    private static boolean matches(String provided, String expected) {
        if (provided == null || provided.isBlank() || expected == null || expected.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                provided.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8)
        );
    }
}
