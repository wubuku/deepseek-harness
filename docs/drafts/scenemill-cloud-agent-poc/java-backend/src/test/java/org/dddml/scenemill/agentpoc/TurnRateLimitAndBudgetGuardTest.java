package org.dddml.scenemill.agentpoc;

import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.llm.LlmUsageLedgerService;
import org.dddml.scenemill.agentpoc.orchestrator.TurnRateLimitAndBudgetGuard;
import org.dddml.scenemill.agentpoc.persistence.AgentPersistenceService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Proves the in-process slot accounting closes the pre-lease TOCTOU window: a
 * simultaneous burst past the tenant limit is rejected, and released slots are
 * reusable instead of leaking into a permanent 429.
 */
class TurnRateLimitAndBudgetGuardTest {

    private static AgentPocProperties propsWithLimit(int maxConcurrent) {
        return new AgentPocProperties(
                null, null, null, null, null, null, null, null, null,
                300L, 30L, 120L, true, maxConcurrent, new BigDecimal("10000.0000"), false
        );
    }

    @Test
    void simultaneousBurstOfTenAdmitsExactlyFiveAndReleasesSlotsForReuse() throws Exception {
        AgentPersistenceService persistenceService = mock(AgentPersistenceService.class);
        LlmUsageLedgerService usageLedgerService = mock(LlmUsageLedgerService.class);
        when(persistenceService.countActiveLeasesForTenant(anyString())).thenReturn(0);
        when(usageLedgerService.getTodayCreditsForTenant(anyString())).thenReturn(BigDecimal.ZERO);

        var guard = new TurnRateLimitAndBudgetGuard(persistenceService, usageLedgerService, propsWithLimit(5));

        int attempts = 10;
        CountDownLatch startGate = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        List<Future<Object>> futures = new ArrayList<>();
        for (int i = 0; i < attempts; i++) {
            futures.add(pool.submit(() -> {
                startGate.await();
                try {
                    return guard.acquireSlotOrThrow("tenant-burst");
                } catch (TurnRateLimitAndBudgetGuard.RateLimitExceededException ex) {
                    return ex;
                }
            }));
        }
        startGate.countDown();

        List<Object> outcomes = new ArrayList<>();
        for (Future<Object> future : futures) {
            outcomes.add(future.get(10, TimeUnit.SECONDS));
        }
        pool.shutdown();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();

        long admitted = outcomes.stream().filter(TurnRateLimitAndBudgetGuard.TurnSlot.class::isInstance).count();
        long rejected = outcomes.stream().filter(TurnRateLimitAndBudgetGuard.RateLimitExceededException.class::isInstance).count();
        assertThat(admitted).isEqualTo(5);
        assertThat(rejected).isEqualTo(5);

        // Slots release exactly once even if callers double-close, and freed
        // slots admit a fresh burst instead of leaking into permanent 429s.
        for (Object outcome : outcomes) {
            if (outcome instanceof TurnRateLimitAndBudgetGuard.TurnSlot slot) {
                slot.close();
                slot.close();
            }
        }

        List<TurnRateLimitAndBudgetGuard.TurnSlot> reacquired = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            reacquired.add(guard.acquireSlotOrThrow("tenant-burst"));
        }
        assertThatThrownBy(() -> guard.acquireSlotOrThrow("tenant-burst"))
                .isInstanceOf(TurnRateLimitAndBudgetGuard.RateLimitExceededException.class);

        for (TurnRateLimitAndBudgetGuard.TurnSlot slot : reacquired) {
            slot.close();
        }
    }

    @Test
    void databaseLeasesCountTowardTheLimitEvenWithoutLocalSlots() {
        AgentPersistenceService persistenceService = mock(AgentPersistenceService.class);
        LlmUsageLedgerService usageLedgerService = mock(LlmUsageLedgerService.class);
        when(persistenceService.countActiveLeasesForTenant("tenant-db")).thenReturn(5);
        when(usageLedgerService.getTodayCreditsForTenant(anyString())).thenReturn(BigDecimal.ZERO);

        var guard = new TurnRateLimitAndBudgetGuard(persistenceService, usageLedgerService, propsWithLimit(5));
        assertThatThrownBy(() -> guard.acquireSlotOrThrow("tenant-db"))
                .isInstanceOf(TurnRateLimitAndBudgetGuard.RateLimitExceededException.class);
    }

    @Test
    void budgetFailureReleasesTheClaimedSlotInsteadOfLeakingIt() {
        AgentPersistenceService persistenceService = mock(AgentPersistenceService.class);
        LlmUsageLedgerService usageLedgerService = mock(LlmUsageLedgerService.class);
        when(persistenceService.countActiveLeasesForTenant("tenant-budget")).thenReturn(0);
        // First claim sees an exhausted budget; the follow-up claim (after the
        // failed one released its slot) sees a fresh day with remaining credits.
        when(usageLedgerService.getTodayCreditsForTenant("tenant-budget"))
                .thenReturn(new BigDecimal("10000.0000"))
                .thenReturn(BigDecimal.ZERO);

        var guard = new TurnRateLimitAndBudgetGuard(persistenceService, usageLedgerService, propsWithLimit(5));
        assertThatThrownBy(() -> guard.acquireSlotOrThrow("tenant-budget"))
                .isInstanceOf(TurnRateLimitAndBudgetGuard.BudgetExceededException.class);

        // The failed claim must not have consumed a slot: the next claim succeeds.
        try (var slot = guard.acquireSlotOrThrow("tenant-budget")) {
            assertThat(slot).isNotNull();
        }
    }

    @Test
    void detachedSlotCloseIsANoOpSafeForTestStubs() {
        var detached = new TurnRateLimitAndBudgetGuard.TurnSlot();
        detached.close();
        detached.close();
        assertThat(detached).isNotNull();
    }
}
