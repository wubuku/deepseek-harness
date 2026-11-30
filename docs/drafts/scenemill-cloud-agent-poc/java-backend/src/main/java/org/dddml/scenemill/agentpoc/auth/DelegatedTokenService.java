package org.dddml.scenemill.agentpoc.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.tenant.ScenemillPrincipal;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Set;

/**
 * Issues and verifies short-lived, narrow-scope delegated JWT tokens for a single
 * DSH agent turn. Tokens bind (tenantId, userId, role, projectId, sessionId, allowedDomains)
 * and expire in 5 minutes by default.
 */
@Service
public class DelegatedTokenService {

    private static final String ISSUER = "scenemill-agent-control-plane";
    private final SecretKey signingKey;
    private final long ttlSeconds;

    public DelegatedTokenService(AgentPocProperties props) {
        byte[] keyBytes = Decoders.BASE64.decode(props.jwtSecretBase64());
        this.signingKey = Keys.hmacShaKeyFor(keyBytes);
        this.ttlSeconds = props.delegatedTokenTtlSeconds() > 0 ? props.delegatedTokenTtlSeconds() : 300;
    }

    public String issueTurnToken(
            ScenemillPrincipal principal,
            String projectId,
            String sessionId,
            List<String> allowedDomains
    ) {
        if (!principal.canAccessProject(projectId)) {
            throw new SecurityException("Principal is not authorized for project " + projectId);
        }
        Instant now = Instant.now();
        return Jwts.builder()
                .issuer(ISSUER)
                .subject(principal.userId())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(ttlSeconds)))
                .claim("tenantId", principal.tenantId())
                .claim("role", principal.role())
                .claim("projectId", projectId)
                .claim("sessionId", sessionId)
                .claim("allowedDomains", allowedDomains)
                .claim("actingVia", "dsh_agent")
                .signWith(signingKey)
                .compact();
    }

    public DelegatedClaims verify(String jwt) {
        Claims claims = Jwts.parser()
                .requireIssuer(ISSUER)
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(jwt)
                .getPayload();

        @SuppressWarnings("unchecked")
        List<String> domains = claims.get("allowedDomains", List.class);
        String projectId = claims.get("projectId", String.class);
        return new DelegatedClaims(
                claims.getSubject(),
                claims.get("tenantId", String.class),
                claims.get("role", String.class),
                projectId,
                claims.get("sessionId", String.class),
                domains == null ? Set.of() : Set.copyOf(domains)
        );
    }

    public record DelegatedClaims(
            String userId,
            String tenantId,
            String role,
            String projectId,
            String sessionId,
            Set<String> allowedDomains
    ) {
    }
}
