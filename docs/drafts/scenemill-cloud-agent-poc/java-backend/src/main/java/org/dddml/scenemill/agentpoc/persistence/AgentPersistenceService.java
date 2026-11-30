package org.dddml.scenemill.agentpoc.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.tenant.TenantGucHelper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * PostgreSQL + FORCE RLS externalized session persistence for DSH.
 *
 * Strictly adheres to SceneMill guardrails:
 * - Zero `SELECT ... FOR UPDATE`: single-writer exclusivity, cooperative cancel, and fencing
 *   use atomic `UPDATE ... RETURNING` CAS on `agent_session_lease`.
 * - Every transaction binds transaction-local `app.current_tenant_id` via `TenantGucHelper`.
 * - Enforces event/batch byte bounds and redacts presigned URL query signatures before persistence.
 */
@Service
public class AgentPersistenceService {

    public static final int MAX_SINGLE_EVENT_BYTES = 262_144; // 256 KiB
    public static final int MAX_BATCH_BYTES = 1_048_576;      // 1 MiB

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate txTemplate;
    private final TenantGucHelper tenantGucHelper;
    private final ObjectMapper objectMapper;
    private final long leaseTtlSeconds;

    public AgentPersistenceService(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate txTemplate,
            TenantGucHelper tenantGucHelper,
            ObjectMapper objectMapper,
            AgentPocProperties props
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.txTemplate = txTemplate;
        this.tenantGucHelper = tenantGucHelper;
        this.objectMapper = objectMapper;
        this.leaseTtlSeconds = props.effectiveLeaseTtlSeconds();
    }

    public OpenSessionResult createSession(
            String tenantId,
            String sessionId,
            String projectId,
            String ownerUserId,
            String preset,
            Map<String, Object> header,
            int inheritedEventCount,
            String workerId
    ) {
        return txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            String headerJson = SignedUrlSanitizer.sanitizeJson(toJson(header));
            int formatVersion = header.get("version") instanceof Number n ? n.intValue() : 2;
            try {
                jdbcTemplate.update(
                        """
                        INSERT INTO agent_session (id, tenant_id, project_id, owner_user_id, preset, format_version, header_json, inherited_count)
                        VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                        """,
                        sessionId, tenantId, projectId, ownerUserId, preset, formatVersion, headerJson, inheritedEventCount
                );
                jdbcTemplate.update(
                        """
                        INSERT INTO agent_session_lease (session_id, tenant_id, owner_worker_id, generation, lease_expires_at, cancel_requested_at)
                        VALUES (?, ?, ?, 1, NOW() + make_interval(secs => ?), NULL)
                        """,
                        sessionId, tenantId, workerId, leaseTtlSeconds
                );
            } catch (DuplicateKeyException ex) {
                throw new SessionAlreadyExistsException(sessionId);
            }
            return new OpenSessionResult(header, -1, 1L, 0L, inheritedEventCount, projectId, ownerUserId, preset);
        });
    }

    public OpenSessionResult openSession(String tenantId, String sessionId, String access, String workerId) {
        return txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            SessionRow row = querySessionRow(sessionId)
                    .orElseThrow(() -> new SessionNotFoundException(sessionId));

            long generation = 0L;
            if ("write".equals(access)) {
                List<Long> claimed = jdbcTemplate.query(
                        """
                        UPDATE agent_session_lease
                           SET owner_worker_id     = ?,
                               generation          = generation + 1,
                               lease_expires_at    = NOW() + make_interval(secs => ?),
                               cancel_requested_at = NULL,
                               updated_at          = NOW()
                         WHERE session_id = ?
                           AND (lease_expires_at <= NOW() OR owner_worker_id = ?)
                        RETURNING generation
                        """,
                        (rs, i) -> rs.getLong(1),
                        workerId, leaseTtlSeconds, sessionId, workerId
                );
                if (claimed.isEmpty()) {
                    throw new SessionAlreadyOwnedException(sessionId);
                }
                generation = claimed.getFirst();
            }

            return new OpenSessionResult(
                    fromJsonMap(row.headerJson()),
                    row.lastSeq(),
                    generation,
                    row.revision(),
                    row.inheritedCount(),
                    row.projectId(),
                    row.ownerUserId(),
                    row.preset()
            );
        });
    }

    public Optional<SessionSnapshot> statSession(String tenantId, String sessionId) {
        return txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            return querySessionRow(sessionId).map(r -> new SessionSnapshot(
                    fromJsonMap(r.headerJson()),
                    r.lastSeq(),
                    r.revision(),
                    r.projectId(),
                    r.preset()
            ));
        });
    }

    public List<Map<String, Object>> readEvents(String tenantId, String sessionId, int offset, int limit) {
        return txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            if (querySessionRow(sessionId).isEmpty()) {
                throw new SessionNotFoundException(sessionId);
            }
            return jdbcTemplate.query(
                    """
                    SELECT payload_json::text
                      FROM agent_session_event
                     WHERE session_id = ? AND seq >= ?
                     ORDER BY seq ASC
                     LIMIT ?
                    """,
                    (rs, i) -> fromJsonMap(rs.getString(1)),
                    sessionId, offset, Math.min(limit, 10000)
            );
        });
    }

    public AppendResult appendEvents(
            String tenantId,
            String sessionId,
            String workerId,
            long generation,
            List<Map<String, Object>> events
    ) {
        return txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            assertAndRenewLease(sessionId, workerId, generation);

            if (events == null || events.isEmpty()) {
                SessionRow row = querySessionRow(sessionId).orElseThrow(() -> new SessionNotFoundException(sessionId));
                return new AppendResult(row.lastSeq(), row.revision());
            }

            SessionRow row = querySessionRow(sessionId).orElseThrow(() -> new SessionNotFoundException(sessionId));
            int expectedNextSeq = row.lastSeq() + 1;
            int firstSeq = ((Number) events.getFirst().get("seq")).intValue();
            if (firstSeq != expectedNextSeq) {
                throw new IllegalArgumentException(
                        "Non-contiguous seq for session " + sessionId + ": expected " + expectedNextSeq + ", got " + firstSeq
                );
            }

            List<Object[]> batchArgs = new ArrayList<>(events.size());
            int totalBatchBytes = 0;
            int lastSeq = row.lastSeq();
            for (Map<String, Object> evt : events) {
                int seq = ((Number) evt.get("seq")).intValue();
                String eventType = String.valueOf(evt.getOrDefault("type", "unknown"));
                String sanitized = SignedUrlSanitizer.sanitizeJson(toJson(evt));
                int byteLen = sanitized.getBytes(StandardCharsets.UTF_8).length;
                if (byteLen > MAX_SINGLE_EVENT_BYTES) {
                    throw new PayloadTooLargeException(
                            "Single session event exceeds limit (" + byteLen + " > " + MAX_SINGLE_EVENT_BYTES + " bytes)"
                    );
                }
                totalBatchBytes += byteLen;
                if (totalBatchBytes > MAX_BATCH_BYTES) {
                    throw new PayloadTooLargeException(
                            "Session event batch exceeds limit (" + totalBatchBytes + " > " + MAX_BATCH_BYTES + " bytes)"
                    );
                }
                batchArgs.add(new Object[]{sessionId, tenantId, seq, eventType, sanitized});
                lastSeq = seq;
            }

            jdbcTemplate.batchUpdate(
                    """
                    INSERT INTO agent_session_event (session_id, tenant_id, seq, event_type, payload_json)
                    VALUES (?, ?, ?, ?, ?::jsonb)
                    """,
                    batchArgs
            );

            long newRevision = jdbcTemplate.queryForObject(
                    """
                    UPDATE agent_session
                       SET last_seq = ?, revision = revision + 1, updated_at = NOW()
                     WHERE id = ?
                    RETURNING revision
                    """,
                    Long.class,
                    lastSeq, sessionId
            );
            return new AppendResult(lastSeq, newRevision);
        });
    }

    public LeaseRenewResult flushLease(String tenantId, String sessionId, String workerId, long generation) {
        return txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            return assertAndRenewLease(sessionId, workerId, generation);
        });
    }

    public LeaseRenewResult renewLease(String tenantId, String sessionId, String workerId, long generation) {
        return txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            return assertAndRenewLease(sessionId, workerId, generation);
        });
    }

    /**
     * Atomically marks an active lease with `cancel_requested_at = NOW()` so any Worker
     * replica holding the lease cancels cooperatively on its next heartbeat.
     */
    public Optional<LeaseInfo> requestCancel(String tenantId, String sessionId) {
        return txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            List<LeaseInfo> rows = jdbcTemplate.query(
                    """
                    UPDATE agent_session_lease
                       SET cancel_requested_at = COALESCE(cancel_requested_at, NOW()),
                           updated_at          = NOW()
                     WHERE session_id = ?
                       AND lease_expires_at > NOW()
                    RETURNING owner_worker_id, generation, lease_expires_at
                    """,
                    (rs, i) -> new LeaseInfo(
                            rs.getString("owner_worker_id"),
                            rs.getLong("generation"),
                            rs.getObject("lease_expires_at", OffsetDateTime.class)
                    ),
                    sessionId
            );
            return rows.stream().findFirst();
        });
    }

    public Optional<LeaseInfo> findActiveLease(String tenantId, String sessionId) {
        return txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            List<LeaseInfo> rows = jdbcTemplate.query(
                    """
                    SELECT owner_worker_id, generation, lease_expires_at
                      FROM agent_session_lease
                     WHERE session_id = ?
                       AND lease_expires_at > NOW()
                    """,
                    (rs, i) -> new LeaseInfo(
                            rs.getString("owner_worker_id"),
                            rs.getLong("generation"),
                            rs.getObject("lease_expires_at", OffsetDateTime.class)
                    ),
                    sessionId
            );
            return rows.stream().findFirst();
        });
    }

    public int countActiveLeasesForTenant(String tenantId) {
        return txTemplate.execute(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM agent_session_lease WHERE lease_expires_at > NOW()",
                    Integer.class
            );
            return count == null ? 0 : count;
        });
    }

    public void releaseLease(String tenantId, String sessionId, String workerId, long generation) {
        txTemplate.executeWithoutResult(status -> {
            tenantGucHelper.bindTransactionLocalTenant(tenantId);
            jdbcTemplate.update(
                    """
                    UPDATE agent_session_lease
                       SET lease_expires_at = NOW(), cancel_requested_at = NULL, updated_at = NOW()
                     WHERE session_id = ? AND owner_worker_id = ? AND generation = ?
                    """,
                    sessionId, workerId, generation
            );
        });
    }

    private LeaseRenewResult assertAndRenewLease(String sessionId, String workerId, long generation) {
        List<LeaseRenewResult> rows = jdbcTemplate.query(
                """
                UPDATE agent_session_lease
                   SET lease_expires_at = NOW() + make_interval(secs => ?), updated_at = NOW()
                 WHERE session_id = ?
                   AND owner_worker_id = ?
                   AND generation = ?
                   AND lease_expires_at > NOW()
                RETURNING generation, (cancel_requested_at IS NOT NULL) AS cancel_requested
                """,
                (rs, i) -> new LeaseRenewResult(rs.getLong("generation"), rs.getBoolean("cancel_requested")),
                leaseTtlSeconds, sessionId, workerId, generation
        );
        if (rows.isEmpty()) {
            throw new FencingGenerationMismatchException(sessionId, generation);
        }
        return rows.getFirst();
    }

    private Optional<SessionRow> querySessionRow(String sessionId) {
        try {
            SessionRow row = jdbcTemplate.queryForObject(
                    """
                    SELECT id, project_id, owner_user_id, preset, header_json::text, inherited_count, last_seq, revision, updated_at
                      FROM agent_session
                     WHERE id = ?
                    """,
                    (rs, i) -> new SessionRow(
                            rs.getString("id"),
                            rs.getString("project_id"),
                            rs.getString("owner_user_id"),
                            rs.getString("preset"),
                            rs.getString("header_json"),
                            rs.getInt("inherited_count"),
                            rs.getInt("last_seq"),
                            rs.getLong("revision"),
                            rs.getObject("updated_at", OffsetDateTime.class)
                    ),
                    sessionId
            );
            return Optional.ofNullable(row);
        } catch (EmptyResultDataAccessException ex) {
            return Optional.empty();
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize JSON", ex);
        }
    }

    private Map<String, Object> fromJsonMap(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to parse stored JSON", ex);
        }
    }

    record SessionRow(
            String id, String projectId, String ownerUserId, String preset,
            String headerJson, int inheritedCount, int lastSeq, long revision, OffsetDateTime updatedAt
    ) {}

    public record OpenSessionResult(
            Map<String, Object> header, int lastSeq, long generation, long revision,
            int inheritedEventCount, String projectId, String ownerUserId, String preset
    ) {}

    public record SessionSnapshot(
            Map<String, Object> header, int lastSeq, long revision, String projectId, String preset
    ) {}

    public record AppendResult(int lastSeq, long revision) {}

    public record LeaseInfo(String ownerWorkerId, long generation, OffsetDateTime leaseExpiresAt) {}

    public record LeaseRenewResult(long generation, boolean cancelRequested) {}

    public static class SessionAlreadyExistsException extends RuntimeException {
        public SessionAlreadyExistsException(String id) { super("Session already exists: " + id); }
    }

    public static class SessionNotFoundException extends RuntimeException {
        public SessionNotFoundException(String id) { super("Session not found: " + id); }
    }

    public static class SessionAlreadyOwnedException extends RuntimeException {
        public SessionAlreadyOwnedException(String id) { super("Session write lease held by another worker: " + id); }
    }

    public static class FencingGenerationMismatchException extends RuntimeException {
        public FencingGenerationMismatchException(String id, long gen) {
            super("Fencing rejected for session " + id + " at stale or expired generation " + gen);
        }
    }

    public static class PayloadTooLargeException extends RuntimeException {
        public PayloadTooLargeException(String msg) { super(msg); }
    }
}
