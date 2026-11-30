package org.dddml.scenemill.agentpoc;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.llm.InternalLlmProxyController;
import org.dddml.scenemill.agentpoc.llm.LlmUsageLedgerService;
import org.dddml.scenemill.agentpoc.llm.ModelCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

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
            new BigDecimal("10000.0000"),
            false
    );

    private final ModelCatalog modelCatalog = new ModelCatalog();
    private final LlmUsageLedgerService ledgerService = mock(LlmUsageLedgerService.class);
    private final InternalLlmProxyController controller =
            new InternalLlmProxyController(modelCatalog, ledgerService, props, new ObjectMapper());

    private final DelegatedTokenService.DelegatedClaims validClaims =
            new DelegatedTokenService.DelegatedClaims("u-1", "t-1", "PRODUCER", "proj-1", "sess-1", Set.of("script"));

    @Test
    void rejectsMissingClaimsWith401AndUnregisteredModelWith400() {
        var unauth = controller.chatCompletions(null, Map.of("model", "deepseek-chat"));
        assertThat(unauth.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        var disallowed = controller.chatCompletions(validClaims, Map.of("model", "unregistered-rogue-model"));
        assertThat(disallowed.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void streamsOpenAiCompatibleSseAndRecordsCreditsLedger() throws Exception {
        var res = controller.chatCompletions(validClaims, Map.of("model", "deepseek-chat", "stream", true));
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        res.getBody().writeTo(out);
        String body = out.toString(StandardCharsets.UTF_8);
        assertThat(body).contains("data: ");
        assertThat(body).contains("tenant=t-1");
        assertThat(body).contains("data: [DONE]");

        verify(ledgerService).recordUsage(
                eq("t-1"), eq("proj-1"), eq("sess-1"), eq("u-1"),
                eq("deepseek-chat"), anyInt(), anyInt(), any(BigDecimal.class)
        );
    }

    @Test
    void surfaces502OnSimulatedUpstreamFailure() {
        var res = controller.chatCompletions(validClaims, Map.of("model", "force-502-model"));
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }
}
