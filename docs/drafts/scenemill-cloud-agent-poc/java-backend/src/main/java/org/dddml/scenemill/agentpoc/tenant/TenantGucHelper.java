package org.dddml.scenemill.agentpoc.tenant;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Binds transaction-local PostgreSQL GUC `app.current_tenant_id` inside an active
 * transaction (`is_local = true`), matching SceneMill's RLS + NOBYPASSRLS guardrail.
 * Fail-closed: if tenantId is blank, refuses before touching the database.
 */
@Component
public class TenantGucHelper {

    private final JdbcTemplate jdbcTemplate;

    public TenantGucHelper(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void bindTransactionLocalTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalStateException("TenantContext is missing; refusing RLS query (fail-closed)");
        }
        jdbcTemplate.queryForObject(
                "SELECT set_config('app.current_tenant_id', ?, true)",
                String.class,
                tenantId
        );
    }
}
