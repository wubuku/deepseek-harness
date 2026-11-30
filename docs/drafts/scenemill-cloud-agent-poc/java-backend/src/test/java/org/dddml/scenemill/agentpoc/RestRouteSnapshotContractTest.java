package org.dddml.scenemill.agentpoc;

import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.auth.UserJwtService;
import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.config.SecurityConfig;
import org.dddml.scenemill.agentpoc.llm.ModelCatalog;
import org.dddml.scenemill.agentpoc.orchestrator.AgentSessionController;
import org.dddml.scenemill.agentpoc.orchestrator.DshWorkerClient;
import org.dddml.scenemill.agentpoc.orchestrator.SessionStreamBroadcaster;
import org.dddml.scenemill.agentpoc.orchestrator.TurnRateLimitAndBudgetGuard;
import org.dddml.scenemill.agentpoc.persistence.AgentPersistenceService;
import org.dddml.scenemill.agentpoc.proposal.AgentProposalController;
import org.dddml.scenemill.agentpoc.proposal.AgentProposalService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the public `/api/agent/**` route contract against accidental endpoint drift.
 */
@WebMvcTest(controllers = {AgentSessionController.class, AgentProposalController.class})
@Import({SecurityConfig.class, UserJwtService.class, DelegatedTokenService.class, ModelCatalog.class, SessionStreamBroadcaster.class})
@EnableConfigurationProperties(AgentPocProperties.class)
@ActiveProfiles("test")
class RestRouteSnapshotContractTest {

    @Autowired
    private RequestMappingHandlerMapping handlerMapping;

    @MockBean
    private AgentPersistenceService persistenceService;

    @MockBean
    private DshWorkerClient workerClient;

    @MockBean
    private TurnRateLimitAndBudgetGuard rateLimitAndBudgetGuard;

    @MockBean
    private AgentProposalService proposalService;

    @Test
    void matchesExpectedPublicAgentRouteSnapshot() {
        Set<String> routes = new TreeSet<>();
        handlerMapping.getHandlerMethods().forEach((info, method) -> {
            if (info.getPathPatternsCondition() == null) return;
            for (var pattern : info.getPathPatternsCondition().getPatternValues()) {
                if (!pattern.startsWith("/api/agent/")) continue;
                for (var httpMethod : info.getMethodsCondition().getMethods()) {
                    routes.add(httpMethod.name() + " " + pattern);
                }
            }
        });

        assertThat(routes).containsExactly(
                "GET /api/agent/sessions/{sessionId}/events",
                "GET /api/agent/sessions/{sessionId}/stream",
                "POST /api/agent/proposals/{proposalId}/confirm",
                "POST /api/agent/sessions/{sessionId}/cancel",
                "POST /api/agent/sessions/{sessionId}/turns"
        );
    }
}
