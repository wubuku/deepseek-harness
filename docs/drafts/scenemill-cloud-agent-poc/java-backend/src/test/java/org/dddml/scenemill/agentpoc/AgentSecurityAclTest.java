package org.dddml.scenemill.agentpoc;

import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.auth.UserJwtService;
import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.config.SecurityConfig;
import org.dddml.scenemill.agentpoc.llm.ModelCatalog;
import org.dddml.scenemill.agentpoc.mcp.StatelessMcpController;
import org.dddml.scenemill.agentpoc.orchestrator.AgentSessionController;
import org.dddml.scenemill.agentpoc.orchestrator.DshWorkerClient;
import org.dddml.scenemill.agentpoc.orchestrator.SessionStreamBroadcaster;
import org.dddml.scenemill.agentpoc.orchestrator.TurnRateLimitAndBudgetGuard;
import org.dddml.scenemill.agentpoc.persistence.AgentPersistenceController;
import org.dddml.scenemill.agentpoc.persistence.AgentPersistenceService;
import org.dddml.scenemill.agentpoc.tenant.ScenemillPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {AgentSessionController.class, AgentPersistenceController.class, StatelessMcpController.class})
@Import({SecurityConfig.class, UserJwtService.class, DelegatedTokenService.class, ModelCatalog.class, SessionStreamBroadcaster.class})
@EnableConfigurationProperties(AgentPocProperties.class)
@ActiveProfiles("test")
class AgentSecurityAclTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserJwtService userJwtService;

    @Autowired
    private DelegatedTokenService delegatedTokenService;

    @MockBean
    private AgentPersistenceService persistenceService;

    @MockBean
    private DshWorkerClient workerClient;

    @MockBean
    private TurnRateLimitAndBudgetGuard rateLimitAndBudgetGuard;

    @Test
    void rejectsLegacyDemoHeadersWithoutSignedJwt() throws Exception {
        mockMvc.perform(get("/api/agent/sessions/sess-1/events")
                        .header("X-Demo-Tenant-Id", "tenant-A")
                        .header("X-Demo-User-Id", "user-1")
                        .header("X-Demo-Role", "PRODUCER"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsSameTenantExternalUserAcrossProjectsWith404OnReplayStreamAndCancel() throws Exception {
        ScenemillPrincipal external = new ScenemillPrincipal("u-ext", "tenant-A", "EXTERNAL", Set.of("proj-allowed"));
        String jwt = userJwtService.issueUserToken(external, 300);

        when(persistenceService.statSession("tenant-A", "sess-secret"))
                .thenReturn(Optional.of(new AgentPersistenceService.SessionSnapshot(
                        Map.of("id", "sess-secret"), 5, 1L, "proj-secret", "script_copilot"
                )));

        mockMvc.perform(get("/api/agent/sessions/sess-secret/events")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/agent/sessions/sess-secret/stream")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/agent/sessions/sess-secret/cancel")
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isNotFound());
    }

    @Test
    void enforcesDualSecretRotationOnInternalPersistenceAndDelegatedJwtOnMcp() throws Exception {
        when(persistenceService.statSession("tenant-A", "sess-1")).thenReturn(Optional.empty());

        mockMvc.perform(get("/internal/v1/persistence/sessions/sess-1")
                        .header("X-Internal-Worker-Secret", "test-internal-worker-secret-32chars-minimum")
                        .header("X-Tenant-Id", "tenant-A"))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/internal/v1/persistence/sessions/sess-1")
                        .header("X-Internal-Worker-Secret", "test-previous-worker-secret-32chars-min")
                        .header("X-Tenant-Id", "tenant-A"))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/internal/v1/persistence/sessions/sess-1")
                        .header("X-Internal-Worker-Secret", "wrong-secret")
                        .header("X-Tenant-Id", "tenant-A"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/mcp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .andExpect(status().isUnauthorized());

        var producer = new ScenemillPrincipal("u-1", "tenant-A", "PRODUCER", Set.of());
        String delegated = delegatedTokenService.issueTurnToken(producer, "proj-1", "sess-1", List.of("script"));
        mockMvc.perform(post("/mcp")
                        .header("Authorization", "Bearer " + delegated)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .andExpect(status().isOk());
    }
}
