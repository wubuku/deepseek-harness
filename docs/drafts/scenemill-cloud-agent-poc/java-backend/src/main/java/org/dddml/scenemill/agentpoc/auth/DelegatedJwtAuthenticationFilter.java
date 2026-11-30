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
import java.util.List;

/**
 * Authenticates `/mcp` and `/internal/agent/llm/**` calls at the Spring Security
 * filter layer using short-lived per-turn delegated JWTs.
 * Strictly orthogonal to {@link InternalAuthFilter} (never runs on `/internal/v1/persistence/**`).
 */
public class DelegatedJwtAuthenticationFilter extends OncePerRequestFilter {

    private final DelegatedTokenService delegatedTokenService;

    public DelegatedJwtAuthenticationFilter(DelegatedTokenService delegatedTokenService) {
        this.delegatedTokenService = delegatedTokenService;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !"/mcp".equals(path) && !path.startsWith("/internal/agent/llm/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String authHeader = req.getHeader("Authorization");
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring("Bearer ".length()).trim();
            try {
                DelegatedTokenService.DelegatedClaims claims = delegatedTokenService.verify(token);
                var auth = new UsernamePasswordAuthenticationToken(
                        claims,
                        null,
                        List.of(new SimpleGrantedAuthority("ROLE_DELEGATED_AGENT"))
                );
                SecurityContextHolder.getContext().setAuthentication(auth);
            } catch (Exception ignored) {
                SecurityContextHolder.clearContext();
            }
        }
        chain.doFilter(req, res);
    }
}
