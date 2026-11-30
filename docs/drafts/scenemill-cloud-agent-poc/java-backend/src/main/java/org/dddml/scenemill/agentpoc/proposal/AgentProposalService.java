package org.dddml.scenemill.agentpoc.proposal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.dto.ConfirmProposalResponse;
import org.dddml.scenemill.agentpoc.llm.ModelCatalog;
import org.dddml.scenemill.agentpoc.tenant.ScenemillPrincipal;
import org.dddml.scenemill.agentpoc.tenant.TenantGucHelper;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable Tier 2 human-confirmation proposal service.
 *
 * Enforces SceneMill redlines:
 * - Authoritative credits computed by Java `ModelCatalog` (never trusts LLM tool args)
 * - Full tenant FORCE RLS + project ACL (404 on unauthorized project)
 * - Atomic CAS claim `UPDATE agent_proposal SET status='EXECUTING' WHERE id=? AND status='PENDING' RETURNING *`
 *   so concurrent double-clicks trigger AT MOST ONE downstream Provider create
 * - External `VideoSubmissionGateway.submit(...)` strictly executed OUTSIDE any DB transaction
 * - Failed submissions transition to terminal `FAILED` (never reset to `PENDING` or auto-retried)
 */
@Service
public class AgentProposalService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate txTemplate;
    private final TenantGucHelper tenantGucHelper;
    private final ModelCatalog modelCatalog;
    private final VideoSubmissionGateway submissionGateway;
    private final ObjectMapper objectMapper;

    public AgentProposalService(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate txTemplate,
            TenantGucHelper tenantGucHelper,
            ModelCatalog modelCatalog,
            VideoSubmissionGateway submissionGateway,
            ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.txTemplate = txTemplate;
        this.tenantGucHelper = tenantGucHelper;
        this.modelCatalog = modelCatalog;
        this.submissionGateway = submissionGateway;
        this.objectMapper = objectMapper;
    }

    public CreatedProposal createProposal(
            DelegatedTokenService.DelegatedClaims claims,
            String actionType,
            Map<String, Object> payload
    ) {
        String publicModelId = String.valueOf(payload.getOrDefault("publicModelId", "seedance-2.0-pro"));
        int durationSeconds = payload.get("durationSeconds") instanceof Number n ? n.intValue() : 5;
        BigDecimal authoritativeCredits = modelCatalog.calculateVideoCredits(publicModelId, durationSeconds);

        String proposalId = "prop_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        String payloadJson = toJson(payload);
        String fingerprint = sha256Hex(claims.tenantId() + "|" + claims.projectId() + "|" + actionType + "|" + payloadJson);

        txTemplate.executeWithoutResult(status -> {
            tenantGucHelper.bindTransactionLocalTenant(claims.tenantId());
            jdbcTemplate.update(
                    """
                    INSERT INTO agent_proposal
                        (id, tenant_id, project_id, session_id, owner_user_id, action_type, action_fingerprint, payload_json, estimated_credits, status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, 'PENDING')
                    """,
                    proposalId, claims.tenantId(), claims.projectId(), claims.sessionId(),
                    claims.userId(), actionType, fingerprint, payloadJson, authoritativeCredits
            );
        });

        return new CreatedProposal(proposalId, authoritativeCredits, "PENDING");
    }

    /**
     * Confirm and execute a persisted proposal.
     * Transaction layout: short read/check -> short CAS claim -> NO-TX external submit -> short terminal apply.
     */
    public ConfirmProposalResponse confirmProposal(
            ScenemillPrincipal principal,
            String proposalId,
            BigDecimal displayedEstimatedCredits
    ) {
        // 1. Short read + project ACL check (fail-closed 404)
        ProposalRow loaded = txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(principal.tenantId());
            return findById(proposalId).orElse(null);
        });
        if (loaded == null || !principal.canAccessProject(loaded.projectId())) {
            throw new ProposalNotFoundException(proposalId);
        }

        // 2. Authoritative quote + displayedEstimatedCredits price-increase guard
        Map<String, Object> payload = fromJsonMap(loaded.payloadJson());
        String publicModelId = String.valueOf(payload.getOrDefault("publicModelId", "seedance-2.0-pro"));
        int durationSeconds = payload.get("durationSeconds") instanceof Number n ? n.intValue() : 5;
        BigDecimal authoritativeCredits = modelCatalog.calculateVideoCredits(publicModelId, durationSeconds);

        if (displayedEstimatedCredits != null && authoritativeCredits.compareTo(displayedEstimatedCredits) > 0) {
            throw new PriceIncreasedException(proposalId, displayedEstimatedCredits, authoritativeCredits);
        }

        // 3. Atomic CAS claim: PENDING -> EXECUTING (zero SELECT ... FOR UPDATE)
        Optional<ProposalRow> claimed = txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(principal.tenantId());
            List<ProposalRow> rows = jdbcTemplate.query(
                    """
                    UPDATE agent_proposal
                       SET status = 'EXECUTING', confirmed_at = NOW(), updated_at = NOW()
                     WHERE id = ? AND status = 'PENDING'
                    RETURNING id, tenant_id, project_id, session_id, owner_user_id, action_type, payload_json::text, estimated_credits, status, target_task_id, error_code
                    """,
                    (rs, i) -> mapRow(rs),
                    proposalId
            );
            return rows.stream().findFirst();
        });

        if (claimed.isEmpty()) {
            // Re-read current state to return deterministic conflict details
            ProposalRow current = txTemplate.execute(status -> {
                tenantGucHelper.bindTransactionLocalTenant(principal.tenantId());
                return findById(proposalId).orElse(loaded);
            });
            throw new ProposalAlreadyProcessedException(proposalId, current.status(), current.targetTaskId(), authoritativeCredits);
        }

        // 4. External Provider submit STRICTLY OUTSIDE any database transaction
        VideoSubmissionGateway.SubmissionResult result;
        try {
            result = submissionGateway.submit(new VideoSubmissionGateway.SubmissionCommand(
                    proposalId,
                    principal.tenantId(),
                    loaded.projectId(),
                    principal.userId(),
                    loaded.actionType(),
                    payload,
                    authoritativeCredits
            ));
        } catch (Exception ex) {
            result = new VideoSubmissionGateway.SubmissionResult(false, null, "SUBMISSION_EXCEPTION");
        }

        // 5. Short terminal state apply: EXECUTED or terminal FAILED (never back to PENDING)
        String finalStatus = result.accepted() ? "EXECUTED" : "FAILED";
        String targetTaskId = result.targetTaskId();
        String errorCode = result.accepted() ? null : (result.errorCode() != null ? result.errorCode() : "SUBMISSION_REJECTED");

        txTemplate.executeWithoutResult(status -> {
            tenantGucHelper.bindTransactionLocalTenant(principal.tenantId());
            jdbcTemplate.update(
                    """
                    UPDATE agent_proposal
                       SET status = ?, target_task_id = ?, error_code = ?, updated_at = NOW()
                     WHERE id = ? AND status = 'EXECUTING'
                    """,
                    finalStatus, targetTaskId, errorCode, proposalId
            );
        });

        return new ConfirmProposalResponse(proposalId, finalStatus, targetTaskId, authoritativeCredits, errorCode);
    }

    private Optional<ProposalRow> findById(String proposalId) {
        try {
            ProposalRow row = jdbcTemplate.queryForObject(
                    """
                    SELECT id, tenant_id, project_id, session_id, owner_user_id, action_type, payload_json::text, estimated_credits, status, target_task_id, error_code
                      FROM agent_proposal
                     WHERE id = ?
                    """,
                    (rs, i) -> mapRow(rs),
                    proposalId
            );
            return Optional.ofNullable(row);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    private ProposalRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new ProposalRow(
                rs.getString("id"),
                rs.getString("tenant_id"),
                rs.getString("project_id"),
                rs.getString("session_id"),
                rs.getString("owner_user_id"),
                rs.getString("action_type"),
                rs.getString("payload_json"),
                rs.getBigDecimal("estimated_credits"),
                rs.getString("status"),
                rs.getString("target_task_id"),
                rs.getString("error_code")
        );
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize proposal JSON", ex);
        }
    }

    private Map<String, Object> fromJsonMap(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to parse proposal JSON", ex);
        }
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    record ProposalRow(
            String id, String tenantId, String projectId, String sessionId, String ownerUserId,
            String actionType, String payloadJson, BigDecimal estimatedCredits,
            String status, String targetTaskId, String errorCode
    ) {}

    public record CreatedProposal(String proposalId, BigDecimal estimatedCredits, String status) {}

    public static class ProposalNotFoundException extends RuntimeException {
        public ProposalNotFoundException(String id) { super("Proposal not found: " + id); }
    }

    public static class PriceIncreasedException extends RuntimeException {
        private final BigDecimal displayed;
        private final BigDecimal authoritative;
        public PriceIncreasedException(String id, BigDecimal displayed, BigDecimal authoritative) {
            super("Authoritative credits (" + authoritative + ") exceed displayed credits (" + displayed + ") for " + id);
            this.displayed = displayed;
            this.authoritative = authoritative;
        }
        public BigDecimal displayed() { return displayed; }
        public BigDecimal authoritative() { return authoritative; }
    }

    public static class ProposalAlreadyProcessedException extends RuntimeException {
        private final String proposalId;
        private final String currentStatus;
        private final String targetTaskId;
        private final BigDecimal authoritativeCredits;
        public ProposalAlreadyProcessedException(String proposalId, String currentStatus, String targetTaskId, BigDecimal authoritativeCredits) {
            super("Proposal already processed: " + proposalId + " (" + currentStatus + ")");
            this.proposalId = proposalId;
            this.currentStatus = currentStatus;
            this.targetTaskId = targetTaskId;
            this.authoritativeCredits = authoritativeCredits;
        }
        public String proposalId() { return proposalId; }
        public String currentStatus() { return currentStatus; }
        public String targetTaskId() { return targetTaskId; }
        public BigDecimal authoritativeCredits() { return authoritativeCredits; }
    }
}
