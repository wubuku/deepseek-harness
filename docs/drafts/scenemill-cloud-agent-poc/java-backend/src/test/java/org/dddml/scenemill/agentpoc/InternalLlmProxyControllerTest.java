package org.dddml.scenemill.agentpoc;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.llm.InternalLlmProxyController;
import org.dddml.scenemill.agentpoc.tenant.ScenemillPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class InternalLlmProxyControllerTest {

    private final AgentPocProperties props = new AgentPocProperties(
            "http://localhost:3100",
            "test-internal-worker-secret-32chars-minimum",
            "test-previous-worker-secret-32chars-min",
            "dGVzdC1zY2VuZW1pbGwtZGVsZWdhdGVkLWp3dC1zZWNyZXQta2V5LTMyYnl0ZXM=",
            "dGVzdC1zY2VuZW1pbGwtdXNlci1qd3Qtc2VjcmV0LWtleS0zMmJ5dGVzLW1pbg==",
            "http://localhost:18080/mcp",
            "http://localhost:18080/internal/agent/llm",
            "",
            "",
            300,
            30,
            120,
            true,
            5,
            new java.math.BigDecimal("10000.0000"),
            false
    );

    private final DelegatedTokenService tokenService = new DelegatedTokenService(props);
    private final InternalLlmProxyController controller = new InternalLlmProxyController(tokenService, new ObjectMapper());

    @Test
    void rejectsMissingOrInvalidBearerTokenWith401() throws Exception {
        var res = controller.chatCompletions(null, Map.of("model", "deepseek-chat"));
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        var bad = controller.chatCompletions("Bearer invalid.jwt.token", Map.of("model", "deepseek-chat"));
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void streamsOpenAiCompatibleSseWithValidDelegatedToken() throws Exception {
        var principal = new ScenemillPrincipal("u-1", "t-1", "PRODUCER", Set.of());
        String jwt = tokenService.issueTurnToken(principal, "proj-1", "sess-1", List.of("script"));

        var res = controller.chatCompletions("Bearer " + jwt, Map.of("model", "deepseek-chat", "stream", true));
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        res.getBody().writeTo(out);
        String body = out.toString(StandardCharsets.UTF_8);
        assertThat(body).contains("data: ");
        assertThat(body).contains("tenant=t-1");
        assertThat(body).contains("data: [DONE]");
    }

    @Test
    void surfaces502OnSimulatedUpstreamFailure() {
        var principal = new ScenemillPrincipal("u-1", "t-1", "PRODUCER", Set.of());
        String jwt = tokenService.issueTurnToken(principal, "proj-1", "sess-1", List.of("script"));

        var res = controller.chatCompletions("Bearer " + jwt, Map.of("model", "force-502-model"));
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }
}
