package org.dddml.scenemill.agentpoc;

import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.tenant.ScenemillPrincipal;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DelegatedTokenServiceTest {

    private final AgentPocProperties props = new AgentPocProperties(
            "http://localhost:3100",
            "test-secret",
            "cG9jLXNjZW5lbWlsbC1kZWxlZ2F0ZWQtdG9rZW4tc2VjcmV0LTMyYnl0ZXM=",
            "http://localhost:18080/mcp",
            "http://localhost:18080/internal/agent/llm",
            300,
            30,
            120
    );

    @Test
    void issuesAndVerifiesScopedTokenForAuthorizedProducer() {
        DelegatedTokenService service = new DelegatedTokenService(props);
        ScenemillPrincipal producer = new ScenemillPrincipal("u-1", "t-1", "PRODUCER", Set.of());

        String token = service.issueTurnToken(producer, "proj-1", "sess-1", List.of("script", "character"));
        DelegatedTokenService.DelegatedClaims claims = service.verify(token);

        assertThat(claims.userId()).isEqualTo("u-1");
        assertThat(claims.tenantId()).isEqualTo("t-1");
        assertThat(claims.projectId()).isEqualTo("proj-1");
        assertThat(claims.sessionId()).isEqualTo("sess-1");
        assertThat(claims.allowedDomains()).containsExactlyInAnyOrder("script", "character");
    }

    @Test
    void rejectsExternalCollaboratorForUnauthorizedProject() {
        DelegatedTokenService service = new DelegatedTokenService(props);
        ScenemillPrincipal external = new ScenemillPrincipal("u-ext", "t-1", "EXTERNAL", Set.of("proj-allowed"));

        assertThatThrownBy(() -> service.issueTurnToken(external, "proj-secret", "sess-2", List.of("script")))
                .isInstanceOf(SecurityException.class);
    }
}
