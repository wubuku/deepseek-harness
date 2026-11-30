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
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Verifies (and in tests/tooling, issues) standard HS256 user Bearer JWTs
 * that construct an immutable {@link ScenemillPrincipal}.
 * Replaces all insecure PoC `X-Demo-*` headers.
 */
@Service
public class UserJwtService {

    public static final String ISSUER = "scenemill-identity";
    private final SecretKey signingKey;

    public UserJwtService(AgentPocProperties props) {
        String keyB64 = props.userJwtSecretBase64();
        if (keyB64 == null || keyB64.isBlank()) {
            throw new IllegalStateException("agent-poc.user-jwt-secret-base64 must be configured");
        }
        this.signingKey = Keys.hmacShaKeyFor(Decoders.BASE64.decode(keyB64.trim()));
    }

    public String issueUserToken(ScenemillPrincipal principal, long ttlSeconds) {
        Instant now = Instant.now();
        return Jwts.builder()
                .issuer(ISSUER)
                .subject(principal.userId())
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(ttlSeconds > 0 ? ttlSeconds : 3600)))
                .claim("tenantId", principal.tenantId())
                .claim("role", principal.role())
                .claim("grantedProjectIds", principal.grantedProjectIds() == null
                        ? List.of()
                        : List.copyOf(principal.grantedProjectIds()))
                .signWith(signingKey)
                .compact();
    }

    public ScenemillPrincipal verify(String jwt) {
        Claims claims = Jwts.parser()
                .requireIssuer(ISSUER)
                .verifyWith(signingKey)
                .build()
                .parseSignedClaims(jwt)
                .getPayload();

        String userId = claims.getSubject();
        String tenantId = claims.get("tenantId", String.class);
        String role = claims.get("role", String.class);
        if (userId == null || userId.isBlank() || tenantId == null || tenantId.isBlank() || role == null || role.isBlank()) {
            throw new IllegalArgumentException("User JWT missing required subject/tenantId/role claims");
        }

        Object rawProjects = claims.get("grantedProjectIds");
        Set<String> projects = Set.of();
        if (rawProjects instanceof Collection<?> col) {
            projects = col.stream().map(String::valueOf).collect(Collectors.toUnmodifiableSet());
        }
        return new ScenemillPrincipal(userId, tenantId, role, projects);
    }
}
