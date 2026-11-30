package org.dddml.scenemill.agentpoc.orchestrator;

import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.persistence.AgentPersistenceService;
import org.dddml.scenemill.agentpoc.tenant.ScenemillPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Frontend-facing BFF Controller for SceneMill web-studio / circle-web-app.
 *
 * - Enforces ScenemillPrincipal + project ACL (404 on unauthorized project)
 * - Verifies existing session project ownership before starting a Turn
 * - Mints short-lived per-turn delegated MCP & LLM tokens
 * - Streams DSH Worker NDJSON frames out as standard SSE (non-transactional)
 * - Uses active lease metadata to report explicit multi-replica cancel outcomes
 */
@RestController
@RequestMapping("/api/agent/sessions")
public class AgentSessionController {

    private final DshWorkerClient workerClient;
    private final DelegatedTokenService tokenService;
    private final AgentPersistenceService persistenceService;
    private final AgentPocProperties props;

    public AgentSessionController(
            DshWorkerClient workerClient,
            DelegatedTokenService tokenService,
            AgentPersistenceService persistenceService,
            AgentPocProperties props
    ) {
        this.workerClient = workerClient;
        this.tokenService = tokenService;
        this.persistenceService = persistenceService;
        this.props = props;
    }

    @PostMapping(value = "/{sessionId}/turns", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter runTurn(
            @AuthenticationPrincipal ScenemillPrincipal principal,
            @PathVariable String sessionId,
            @RequestBody TurnRequest request
    ) {
        if (!principal.canAccessProject(request.projectId())) {
            throw new ProjectAccessDeniedException(request.projectId());
        }

        // Prevent cross-project session reuse within the same tenant
        var existing = persistenceService.statSession(principal.tenantId(), sessionId);
        if (existing.isPresent() && !existing.get().projectId().equals(request.projectId())) {
            throw new ProjectAccessDeniedException(request.projectId());
        }

        List<String> allowedDomains = resolveDomainsForPreset(request.preset());
        String delegatedToken = tokenService.issueTurnToken(principal, request.projectId(), sessionId, allowedDomains);

        Map<String, Object> workerPayload = new LinkedHashMap<>();
        workerPayload.put("requestId", "req_" + UUID.randomUUID().toString().substring(0, 8));
        workerPayload.put("tenantId", principal.tenantId());
        workerPayload.put("userId", principal.userId());
        workerPayload.put("projectId", request.projectId());
        workerPayload.put("sessionId", sessionId);
        workerPayload.put("preset", request.preset() == null ? "script_copilot" : request.preset());
        if (request.provider() != null && !request.provider().isBlank()) {
            workerPayload.put("provider", request.provider());
        }
        if (request.model() != null && !request.model().isBlank()) {
            workerPayload.put("model", request.model());
        }
        workerPayload.put("prompt", Map.of("text", request.text()));
        workerPayload.put("delegatedAuth", Map.of(
                "mcpEndpoint", props.publicMcpUrl(),
                "mcpToken", delegatedToken,
                "allowedDomains", allowedDomains,
                "llmProxyUrl", props.llmProxyUrl(),
                "llmToken", delegatedToken
        ));
        workerPayload.put("budget", Map.of(
                "maxSteps", 12,
                "maxToolCalls", 24,
                "maxWallClockMs", props.turnTimeoutSeconds() * 1000
        ));

        SseEmitter emitter = new SseEmitter(props.turnTimeoutSeconds() * 1000 + 10_000L);
        workerClient.streamTurnNdjson(workerPayload).subscribe(
                line -> {
                    if (line == null || line.isBlank()) return;
                    try {
                        emitter.send(SseEmitter.event().name("agent").data(line));
                    } catch (IOException ex) {
                        // Browser disconnected; do NOT cancel worker turn so it completes durably in PG
                        emitter.complete();
                    }
                },
                err -> {
                    try {
                        emitter.send(SseEmitter.event().name("agent").data(
                                Map.of("type", "turn_error", "sessionId", sessionId,
                                        "code", "WORKER_UNAVAILABLE",
                                        "message", "DSH Worker stream closed before the Turn finished; "
                                                + "durable events recorded so far can be replayed")));
                    } catch (IOException ignored) {
                        // Browser is already gone.
                    }
                    emitter.complete();
                },
                emitter::complete
        );
        return emitter;
    }

    @PostMapping("/{sessionId}/cancel")
    public ResponseEntity<Map<String, Object>> cancelTurn(
            @AuthenticationPrincipal ScenemillPrincipal principal,
            @PathVariable String sessionId
    ) {
        if (persistenceService.statSession(principal.tenantId(), sessionId).isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "session not found"));
        }

        var activeLease = persistenceService.findActiveLease(principal.tenantId(), sessionId);
        if (activeLease.isEmpty()) {
            return ResponseEntity.ok(Map.of(
                    "cancelled", false,
                    "status", "ALREADY_IDLE",
                    "sessionId", sessionId
            ));
        }

        var outcome = workerClient.cancelSession(sessionId);
        if (outcome.cancelled()) {
            return ResponseEntity.ok(Map.of(
                    "cancelled", true,
                    "status", "CANCELLED",
                    "sessionId", sessionId,
                    "ownerWorkerId", activeLease.get().ownerWorkerId()
            ));
        }
        if ("NOT_ON_THIS_WORKER".equals(outcome.status())) {
            // In a multi-replica deployment, surface explicit routing conflict instead of silent 404
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "cancelled", false,
                    "status", "OWNED_BY_OTHER_WORKER",
                    "sessionId", sessionId,
                    "ownerWorkerId", activeLease.get().ownerWorkerId()
            ));
        }
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                "cancelled", false,
                "status", outcome.status(),
                "sessionId", sessionId,
                "ownerWorkerId", activeLease.get().ownerWorkerId()
        ));
    }

    @GetMapping("/{sessionId}/events")
    public ResponseEntity<?> replayEvents(
            @AuthenticationPrincipal ScenemillPrincipal principal,
            @PathVariable String sessionId,
            @RequestParam(defaultValue = "0") int afterSeq
    ) {
        try {
            var events = persistenceService.readEvents(principal.tenantId(), sessionId, afterSeq, 1000);
            return ResponseEntity.ok(Map.of("sessionId", sessionId, "events", events));
        } catch (AgentPersistenceService.SessionNotFoundException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "session not found"));
        }
    }

    @ExceptionHandler(ProjectAccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> handleAccessDenied() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "project not found"));
    }

    private List<String> resolveDomainsForPreset(String preset) {
        if ("storyboard_director".equals(preset)) {
            return List.of("storyboard", "character");
        }
        return List.of("script", "character");
    }

    public record TurnRequest(String projectId, String preset, String text, String provider, String model) {}

    static class ProjectAccessDeniedException extends RuntimeException {
        ProjectAccessDeniedException(String projectId) {
            super("Unauthorized project: " + projectId);
        }
    }
}
