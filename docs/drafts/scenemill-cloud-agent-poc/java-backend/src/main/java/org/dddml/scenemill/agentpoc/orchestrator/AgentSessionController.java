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
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Frontend-facing BFF Controller for SceneMill web-studio / circle-web-app.
 *
 * - Enforces ScenemillPrincipal + project ACL (404 on unauthorized project)
 * - Mints short-lived per-turn delegated MCP tokens
 * - Streams DSH Worker NDJSON frames out as standard SSE (non-transactional)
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

        List<String> allowedDomains = resolveDomainsForPreset(request.preset());
        String mcpToken = tokenService.issueTurnToken(principal, request.projectId(), sessionId, allowedDomains);

        Map<String, Object> workerPayload = Map.of(
                "requestId", "req_" + UUID.randomUUID().toString().substring(0, 8),
                "tenantId", principal.tenantId(),
                "userId", principal.userId(),
                "projectId", request.projectId(),
                "sessionId", sessionId,
                "preset", request.preset() == null ? "script_copilot" : request.preset(),
                "prompt", Map.of("text", request.text()),
                "delegatedAuth", Map.of(
                        "mcpEndpoint", props.publicMcpUrl(),
                        "mcpToken", mcpToken,
                        "allowedDomains", allowedDomains,
                        "llmProxyUrl", props.llmProxyUrl(),
                        "llmToken", mcpToken
                ),
                "budget", Map.of(
                        "maxSteps", 12,
                        "maxToolCalls", 24,
                        "maxWallClockMs", props.turnTimeoutSeconds() * 1000
                )
        );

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
                    // A Worker that dies mid-Turn (restart, OOM kill, eviction) closes the
                    // NDJSON stream. Report that as a typed frame the client can render and
                    // retry; propagating the transport error would surface a 500 after the
                    // SSE response has already started.
                    try {
                        emitter.send(SseEmitter.event().name("agent").data(
                                Map.of("type", "turn_error", "sessionId", sessionId,
                                        "code", "WORKER_UNAVAILABLE",
                                        "message", "DSH Worker stream closed before the Turn finished; "
                                                + "durable events recorded so far can be replayed")));
                    } catch (IOException ignored) {
                        // The browser is already gone; nothing to deliver.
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
        return ResponseEntity.ok(workerClient.cancelSession(sessionId));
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
        // SceneMill rule: unauthorized project access returns 404 to prevent existence leakage
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "project not found"));
    }

    private List<String> resolveDomainsForPreset(String preset) {
        if ("storyboard_director".equals(preset)) {
            return List.of("storyboard", "character");
        }
        return List.of("script", "character");
    }

    public record TurnRequest(String projectId, String preset, String text) {}

    static class ProjectAccessDeniedException extends RuntimeException {
        ProjectAccessDeniedException(String projectId) {
            super("Unauthorized project: " + projectId);
        }
    }
}
