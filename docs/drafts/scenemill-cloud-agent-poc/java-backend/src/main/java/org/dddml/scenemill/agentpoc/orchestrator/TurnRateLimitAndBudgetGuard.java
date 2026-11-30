package org.dddml.scenemill.agentpoc.orchestrator;

import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.llm.LlmUsageLedgerService;
import org.dddml.scenemill.agentpoc.persistence.AgentPersistenceService;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * Enforces per-tenant active concurrency limits and daily Credits budget caps
 * prior to dispatching a Turn to the headless DSH Worker.
 */
@Component
public class TurnRateLimitAndBudgetGuard {

    private final AgentPersistenceService persistenceService;
    private final LlmUsageLedgerService usageLedgerService;
    private final AgentPocProperties props;

    public TurnRateLimitAndBudgetGuard(
            AgentPersistenceService persistenceService,
            LlmUsageLedgerService usageLedgerService,
            AgentPocProperties props
    ) {
        this.persistenceService = persistenceService;
        this.usageLedgerService = usageLedgerService;
        this.props = props;
    }

    public void checkOrThrow(String tenantId) {
        int activeLeases = persistenceService.countActiveLeasesForTenant(tenantId);
        int maxConcurrent = props.effectiveMaxConcurrentTurnsPerTenant();
        if (activeLeases >= maxConcurrent) {
            throw new RateLimitExceededException(
                    "Tenant active concurrent turns reached limit (" + activeLeases + "/" + maxConcurrent + ")"
            );
        }

        BigDecimal usedToday = usageLedgerService.getTodayCreditsForTenant(tenantId);
        BigDecimal dailyLimit = props.effectiveDailyCreditsLimitPerTenant();
        if (usedToday.compareTo(dailyLimit) >= 0) {
            throw new BudgetExceededException(
                    "Tenant daily LLM credits budget exceeded (" + usedToday + "/" + dailyLimit + ")"
            );
        }
    }

    public static class RateLimitExceededException extends RuntimeException {
        public RateLimitExceededException(String msg) { super(msg); }
    }

    public static class BudgetExceededException extends RuntimeException {
        public BudgetExceededException(String msg) { super(msg); }
    }
}
