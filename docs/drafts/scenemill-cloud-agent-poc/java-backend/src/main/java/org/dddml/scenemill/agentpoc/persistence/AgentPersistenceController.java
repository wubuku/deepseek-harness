package org.dddml.scenemill.agentpoc.persistence;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Internal persistence gateway consumed by DSH Worker's `scenemill-session-http` plugin.
 * Guarded by `ROLE_INTERNAL_WORKER` via `InternalAuthFilter` in SecurityConfig.
 */
@RestController
@RequestMapping("/internal/v1/persistence/sessions")
public class AgentPersistenceController {

    private final AgentPersistenceService persistenceService;

    public AgentPersistenceController(AgentPersistenceService persistenceService) {
        this.persistenceService = persistenceService;
    }

    @PostMapping
    public ResponseEntity<?> create(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @RequestBody CreateSessionRequest req
    ) {
        try {
            var res = persistenceService.createSession(
                    tenantId,
                    req.sessionId(),
                    req.projectId(),
                    req.ownerUserId(),
                    req.preset(),
                    req.header(),
                    req.inheritedEventCount(),
                    req.workerId()
            );
            return ResponseEntity.ok(res);
        } catch (AgentPersistenceService.SessionAlreadyExistsException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/{sessionId}")
    public ResponseEntity<?> stat(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @PathVariable String sessionId
    ) {
        return persistenceService.statSession(tenantId, sessionId)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "not found")));
    }

    @PostMapping("/{sessionId}/open")
    public ResponseEntity<?> open(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @PathVariable String sessionId,
            @RequestBody OpenRequest req
    ) {
        try {
            return ResponseEntity.ok(persistenceService.openSession(tenantId, sessionId, req.access(), req.workerId()));
        } catch (AgentPersistenceService.SessionNotFoundException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
        } catch (AgentPersistenceService.SessionAlreadyOwnedException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/{sessionId}/events")
    public ResponseEntity<?> readEvents(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @PathVariable String sessionId,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "1000") int limit
    ) {
        try {
            return ResponseEntity.ok(Map.of("events", persistenceService.readEvents(tenantId, sessionId, offset, limit)));
        } catch (AgentPersistenceService.SessionNotFoundException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/{sessionId}/events")
    public ResponseEntity<?> appendEvents(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @PathVariable String sessionId,
            @RequestBody AppendRequest req
    ) {
        try {
            return ResponseEntity.ok(persistenceService.appendEvents(
                    tenantId, sessionId, req.workerId(), req.generation(), req.events()
            ));
        } catch (AgentPersistenceService.FencingGenerationMismatchException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
        } catch (AgentPersistenceService.SessionNotFoundException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
        } catch (AgentPersistenceService.PayloadTooLargeException ex) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/{sessionId}/flush")
    public ResponseEntity<?> flush(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @PathVariable String sessionId,
            @RequestBody LeaseRequest req
    ) {
        try {
            var res = persistenceService.flushLease(tenantId, sessionId, req.workerId(), req.generation());
            return ResponseEntity.ok(Map.of("ok", true, "generation", res.generation(), "cancelRequested", res.cancelRequested()));
        } catch (AgentPersistenceService.FencingGenerationMismatchException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/{sessionId}/renew")
    public ResponseEntity<?> renew(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @PathVariable String sessionId,
            @RequestBody LeaseRequest req
    ) {
        try {
            var res = persistenceService.renewLease(tenantId, sessionId, req.workerId(), req.generation());
            return ResponseEntity.ok(Map.of(
                    "renewed", true,
                    "generation", res.generation(),
                    "cancelRequested", res.cancelRequested()
            ));
        } catch (AgentPersistenceService.FencingGenerationMismatchException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/{sessionId}/release")
    public ResponseEntity<?> release(
            @RequestHeader("X-Tenant-Id") String tenantId,
            @PathVariable String sessionId,
            @RequestBody LeaseRequest req
    ) {
        persistenceService.releaseLease(tenantId, sessionId, req.workerId(), req.generation());
        return ResponseEntity.ok(Map.of("released", true));
    }

    public record CreateSessionRequest(
            String sessionId, String projectId, String ownerUserId, String preset,
            Map<String, Object> header, int inheritedEventCount, String workerId
    ) {}

    public record OpenRequest(String access, String workerId) {}

    public record AppendRequest(String workerId, long generation, List<Map<String, Object>> events) {}

    public record LeaseRequest(String workerId, long generation) {}
}
