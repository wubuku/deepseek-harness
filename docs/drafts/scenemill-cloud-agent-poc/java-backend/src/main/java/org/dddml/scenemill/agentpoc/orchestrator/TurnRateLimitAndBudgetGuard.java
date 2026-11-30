package org.dddml.scenemill.agentpoc.orchestrator;

import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.llm.LlmUsageLedgerService;
import org.dddml.scenemill.agentpoc.persistence.AgentPersistenceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Enforces per-tenant active concurrency limits and daily Credits budget caps
 * prior to dispatching a Turn to the headless DSH Worker.
 *
 * <p>Concurrency is claimed in-process BEFORE the Worker HTTP stream starts, so
 * a burst of simultaneous requests cannot race past the limit during the window
 * before the Worker writes its persistence lease. The database active-lease
 * count remains a second guard because every control-plane replica owns only
 * its own local counters.</p>
 */
@Component
public class TurnRateLimitAndBudgetGuard {

    private static final Logger log = LoggerFactory.getLogger(TurnRateLimitAndBudgetGuard.class);

    private final AgentPersistenceService persistenceService;
    private final LlmUsageLedgerService usageLedgerService;
    private final AgentPocProperties props;
    private final ConcurrentHashMap<String, AtomicInteger> inFlightTurnsByTenant = new ConcurrentHashMap<>();

    public TurnRateLimitAndBudgetGuard(
            AgentPersistenceService persistenceService,
            LlmUsageLedgerService usageLedgerService,
            AgentPocProperties props
    ) {
        this.persistenceService = persistenceService;
        this.usageLedgerService = usageLedgerService;
        this.props = props;
    }

    /**
     * Atomically claim one concurrent-Turn slot for the tenant.
     *
     * <p>The returned slot must reach exactly one terminal release when the
     * dispatched Worker stream ends (complete, error, cancellation, or a
     * synchronous failure); {@link TurnSlot#close()} is idempotent, so callers
     * may wire it into every terminal path without double-decrementing the
     * tenant counter.</p>
     *
     * @param tenantId the tenant whose concurrency limit applies
     * @return the claimed slot
     * @throws RateLimitExceededException when the tenant is at its active limit
     * @throws BudgetExceededException when the tenant daily Credits budget is spent
     */
    public TurnSlot acquireSlotOrThrow(String tenantId) {
        int maxConcurrent = props.effectiveMaxConcurrentTurnsPerTenant();
        AtomicInteger localInFlight = inFlightTurnsByTenant.computeIfAbsent(tenantId, key -> new AtomicInteger(0));

        while (true) {
            int local = localInFlight.get();
            int dbActiveLeases = persistenceService.countActiveLeasesForTenant(tenantId);
            int effectiveInFlight = Math.max(local, dbActiveLeases);
            if (effectiveInFlight >= maxConcurrent) {
                log.warn(
                        "Rate limit rejected tenant={} localInFlight={} dbActiveLeases={} limit={}",
                        tenantId, local, dbActiveLeases, maxConcurrent
                );
                throw new RateLimitExceededException(
                        "Tenant active concurrent turns reached limit (" + effectiveInFlight + "/" + maxConcurrent + ")"
                );
            }
            if (localInFlight.compareAndSet(local, local + 1)) {
                break;
            }
        }

        try {
            BigDecimal usedToday = usageLedgerService.getTodayCreditsForTenant(tenantId);
            BigDecimal dailyLimit = props.effectiveDailyCreditsLimitPerTenant();
            if (usedToday.compareTo(dailyLimit) >= 0) {
                throw new BudgetExceededException(
                        "Tenant daily LLM credits budget exceeded (" + usedToday + "/" + dailyLimit + ")"
                );
            }
        } catch (RuntimeException ex) {
            releaseLocalSlot(localInFlight);
            throw ex;
        }

        return new TurnSlot(localInFlight);
    }

    private void releaseLocalSlot(AtomicInteger localInFlight) {
        localInFlight.decrementAndGet();
    }

    /**
     * One claimed concurrent-Turn slot with idempotent release.
     */
    public static final class TurnSlot implements AutoCloseable {
        private final AtomicInteger counter;
        private final AtomicBoolean released = new AtomicBoolean(false);

        TurnSlot(AtomicInteger counter) {
            this.counter = counter;
        }

        /**
         * Detached slot for tests and stubs: {@link #close()} performs no accounting.
         */
        public TurnSlot() {
            this.counter = null;
        }

        @Override
        public void close() {
            if (counter != null && released.compareAndSet(false, true)) {
                counter.decrementAndGet();
            }
        }
    }

    public static class RateLimitExceededException extends RuntimeException {
        public RateLimitExceededException(String msg) { super(msg); }
    }

    public static class BudgetExceededException extends RuntimeException {
        public BudgetExceededException(String msg) { super(msg); }
    }
}
