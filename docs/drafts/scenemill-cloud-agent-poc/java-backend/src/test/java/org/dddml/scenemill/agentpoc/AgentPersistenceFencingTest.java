package org.dddml.scenemill.agentpoc;

import org.dddml.scenemill.agentpoc.persistence.AgentPersistenceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Real PostgreSQL 16 + FORCE RLS + generation CAS fencing verification.
 */
@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
class AgentPersistenceFencingTest {

    /**
     * Registry-mirrored builds may only carry a locally tagged image; override
     * with `-Dscenemill.test.postgres-image=<ref>` when `postgres:16-alpine`
     * is unavailable.
     */
    private static final String POSTGRES_IMAGE =
            System.getProperty("scenemill.test.postgres-image", "postgres:16-alpine");

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(POSTGRES_IMAGE)
            .withDatabaseName("scenemill_poc_test")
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

    @Test
    void enforcesCrossTenantRlsAndGenerationFencing() {
        Map<String, Object> header = Map.of("id", "sess-rls-1", "version", 2, "createdAt", 1700000000000L, "isSeeded", false, "delegationDepth", 0);

        // Tenant A creates session on worker-1 (generation = 1)
        var created = persistenceService.createSession("tenant-A", "sess-rls-1", "proj-1", "user-1", "script_copilot", header, 0, "worker-1");
        assertThat(created.generation()).isEqualTo(1L);

        // Tenant B MUST NOT see Tenant A's session (FORCE RLS -> empty)
        assertThat(persistenceService.statSession("tenant-B", "sess-rls-1")).isEmpty();

        // Worker-1 appends seq 0 at generation 1 -> succeeds
        var appended = persistenceService.appendEvents("tenant-A", "sess-rls-1", "worker-1", 1L, List.of(
                Map.of("seq", 0, "type", "turn/start", "data", Map.of("turn", 1))
        ));
        assertThat(appended.lastSeq()).isEqualTo(0);

        // Worker-1 renews active lease at generation 1 -> succeeds and active lease is observable
        persistenceService.renewLease("tenant-A", "sess-rls-1", "worker-1", 1L);
        var activeLease = persistenceService.findActiveLease("tenant-A", "sess-rls-1");
        assertThat(activeLease).isPresent();
        assertThat(activeLease.get().ownerWorkerId()).isEqualTo("worker-1");
        assertThat(activeLease.get().generation()).isEqualTo(1L);

        // Worker-1 releases lease; active lease clears; Worker-2 opens for write -> generation advances to 2
        persistenceService.releaseLease("tenant-A", "sess-rls-1", "worker-1", 1L);
        assertThat(persistenceService.findActiveLease("tenant-A", "sess-rls-1")).isEmpty();
        var reopened = persistenceService.openSession("tenant-A", "sess-rls-1", "write", "worker-2");
        assertThat(reopened.generation()).isEqualTo(2L);

        // Stale Worker-1 attempts renew or append at generation 1 -> MUST be fenced!
        assertThatThrownBy(() -> persistenceService.renewLease("tenant-A", "sess-rls-1", "worker-1", 1L))
                .isInstanceOf(AgentPersistenceService.FencingGenerationMismatchException.class);
        assertThatThrownBy(() -> persistenceService.appendEvents("tenant-A", "sess-rls-1", "worker-1", 1L, List.of(
                Map.of("seq", 1, "type", "turn/end", "data", Map.of())
        ))).isInstanceOf(AgentPersistenceService.FencingGenerationMismatchException.class);

        // Multi-replica cooperative cancel flag is returned on next renewLease heartbeat
        var cancelMarked = persistenceService.requestCancel("tenant-A", "sess-rls-1");
        assertThat(cancelMarked).isPresent();
        var renewAfterCancel = persistenceService.renewLease("tenant-A", "sess-rls-1", "worker-2", 2L);
        assertThat(renewAfterCancel.cancelRequested()).isTrue();

        // Signed URL query parameters are redacted before persisting to agent_session_event
        persistenceService.appendEvents("tenant-A", "sess-rls-1", "worker-2", 2L, List.of(
                Map.of("seq", 1, "type", "tool/result", "data", Map.of(
                        "url", "https://media.example.invalid/clip.mp4?X-Amz-Signature=dummy-amz&x-tos-signature=dummy-tos"
                ))
        ));
        var stored = persistenceService.readEvents("tenant-A", "sess-rls-1", 1, 10);
        assertThat(stored).hasSize(1);
        String storedText = stored.getFirst().toString();
        assertThat(storedText).doesNotContain("dummy-amz");
        assertThat(storedText).doesNotContain("dummy-tos");
        assertThat(storedText).contains("[REDACTED]");
    }
}
