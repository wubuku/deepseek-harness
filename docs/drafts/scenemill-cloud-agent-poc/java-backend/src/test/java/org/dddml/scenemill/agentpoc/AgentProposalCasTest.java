package org.dddml.scenemill.agentpoc;

import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.persistence.AgentPersistenceService;
import org.dddml.scenemill.agentpoc.proposal.AgentProposalService;
import org.dddml.scenemill.agentpoc.proposal.StubVideoSubmissionGateway;
import org.dddml.scenemill.agentpoc.tenant.ScenemillPrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Real PostgreSQL 16 + FORCE RLS + atomic CAS verification for Tier 2 proposals:
 * - Authoritative credits computed by Java ModelCatalog (ignores LLM-supplied price)
 * - Concurrent double-click confirm triggers VideoSubmissionGateway EXACTLY ONCE
 * - Price-increase guard blocks confirmation when authoritative > displayedEstimatedCredits
 * - Same-tenant EXTERNAL collaborator from another project receives 404 (ProposalNotFoundException)
 */
@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
class AgentProposalCasTest {

    private static final String POSTGRES_IMAGE =
            System.getProperty("scenemill.test.postgres-image", "postgres:16-alpine");

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(POSTGRES_IMAGE)
            .withDatabaseName("scenemill_poc_proposal_test")
            .withUsername("postgres")
            .withPassword("poc_postgres_password");

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "scenemill_app");
        registry.add("spring.datasource.password", () -> "poc_app_password");
        registry.add("spring.flyway.user", postgres::getUsername);
        registry.add("spring.flyway.password", postgres::getPassword);
    }

    @Autowired
    private AgentPersistenceService persistenceService;

    @Autowired
    private AgentProposalService proposalService;

    @Autowired
    private StubVideoSubmissionGateway stubGateway;

    @Test
    void enforcesAuthoritativeQuoteCrossProjectAclPriceGuardAndAtMostOnceConcurrentCas() throws Exception {
        stubGateway.resetInvocationCount();

        Map<String, Object> header = Map.of("id", "sess-prop-1", "version", 2, "createdAt", 1700000000000L, "isSeeded", false, "delegationDepth", 0);
        persistenceService.createSession("tenant-A", "sess-prop-1", "proj-1", "u-1", "storyboard_director", header, 0, "worker-1");

        var claims = new DelegatedTokenService.DelegatedClaims("u-1", "tenant-A", "PRODUCER", "proj-1", "sess-prop-1", Set.of("storyboard"));
        // Even if payload tries to sneak a cheap price, ModelCatalog computes authoritative 5s * 8 = 40.0000 credits
        var created = proposalService.createProposal(claims, "video_submit", Map.of(
                "storyboardPanelId", "panel-01",
                "publicModelId", "seedance-2.0-pro",
                "durationSeconds", 5,
                "visualPrompt", "雨夜街头特写",
                "estimatedCredits", 1
        ));
        assertThat(created.estimatedCredits()).isEqualByComparingTo("40.0000");

        // 1. Same-tenant EXTERNAL user without proj-1 grant MUST get ProposalNotFoundException (404)
        var externalOther = new ScenemillPrincipal("u-ext", "tenant-A", "EXTERNAL", Set.of("proj-other"));
        assertThatThrownBy(() -> proposalService.confirmProposal(externalOther, created.proposalId(), null))
                .isInstanceOf(AgentProposalService.ProposalNotFoundException.class);

        // 2. Price-increase guard blocks if user saw lower displayedEstimatedCredits
        var producer = new ScenemillPrincipal("u-1", "tenant-A", "PRODUCER", Set.of());
        assertThatThrownBy(() -> proposalService.confirmProposal(producer, created.proposalId(), new BigDecimal("30.0000")))
                .isInstanceOf(AgentProposalService.PriceIncreasedException.class);
        assertThat(stubGateway.getInvocationCount()).isZero();

        // 3. Concurrent double-click confirm: EXACTLY ONE succeeds, second gets ProposalAlreadyProcessedException
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger(0);
        AtomicInteger conflicted = new AtomicInteger(0);
        try {
            Runnable confirmTask = () -> {
                try {
                    startGate.await();
                    var res = proposalService.confirmProposal(producer, created.proposalId(), new BigDecimal("40.0000"));
                    if ("EXECUTED".equals(res.status())) {
                        succeeded.incrementAndGet();
                    }
                } catch (AgentProposalService.ProposalAlreadyProcessedException ex) {
                    conflicted.incrementAndGet();
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            };
            Future<?> f1 = pool.submit(confirmTask);
            Future<?> f2 = pool.submit(confirmTask);
            startGate.countDown();
            f1.get();
            f2.get();
        } finally {
            pool.shutdownNow();
        }

        assertThat(succeeded.get()).isEqualTo(1);
        assertThat(conflicted.get()).isEqualTo(1);
        assertThat(stubGateway.getInvocationCount()).isEqualTo(1);
    }
}
