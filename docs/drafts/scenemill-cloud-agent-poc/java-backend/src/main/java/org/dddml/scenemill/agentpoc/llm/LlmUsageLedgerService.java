package org.dddml.scenemill.agentpoc.llm;

import org.dddml.scenemill.agentpoc.tenant.TenantGucHelper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Durable multi-tenant LLM token usage and credits ledger (`agent_llm_usage_ledger`, FORCE RLS).
 */
@Service
public class LlmUsageLedgerService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate txTemplate;
    private final TenantGucHelper tenantGucHelper;

    public LlmUsageLedgerService(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate txTemplate,
            TenantGucHelper tenantGucHelper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.txTemplate = txTemplate;
        this.tenantGucHelper = tenantGucHelper;
    }

    public String recordUsage(
            String tenantId,
            String projectId,
            String sessionId,
            String userId,
            String publicModelId,
            int promptTokens,
            int completionTokens,
            BigDecimal creditsCost
    ) {
        String id = "usage_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        txTemplate.executeWithoutResult(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_llm_usage_ledger
                        (id, tenant_id, project_id, session_id, user_id, public_model_id, prompt_tokens, completion_tokens, credits_cost, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'RECORDED')
                    """,
                    id, tenantId, projectId, sessionId, userId, publicModelId,
                    Math.max(promptTokens, 0), Math.max(completionTokens, 0),
                    creditsCost == null ? BigDecimal.ZERO : creditsCost
            );
        });
        return id;
    }

    public BigDecimal getTodayCreditsForTenant(String tenantId) {
        return txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            BigDecimal total = jdbcTemplate.queryForObject(
                    """
                    SELECT COALESCE(SUM(credits_cost), 0)
                      FROM agent_llm_usage_ledger
                     WHERE created_at >= date_trunc('day', NOW())
                    """,
                    BigDecimal.class
            );
            return total == null ? BigDecimal.ZERO : total;
        });
    }
}
