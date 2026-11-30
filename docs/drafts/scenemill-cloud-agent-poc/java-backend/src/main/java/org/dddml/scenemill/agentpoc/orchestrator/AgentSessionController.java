package org.dddml.scenemill.agentpoc.orchestrator;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.dto.CancelTurnResponse;
import org.dddml.scenemill.agentpoc.dto.ErrorResponse;
import org.dddml.scenemill.agentpoc.dto.ReplayEventsResponse;
import org.dddml.scenemill.agentpoc.dto.TurnRequest;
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
 * - Enforces ScenemillPrincipal + project ACL across EVERY endpoint (404 on unauthorized project)
 * - Enforces kill-switch (`agent-poc.enabled`)
 * - Uses strong-typed DTOs with OpenAPI metadata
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

    @Operation(summary = "Execute a single agent turn and stream NDJSON frames as SSE")
    @ApiResponse(responseCode = "200", description = "SSE event stream started")
    @ApiResponse(responseCode = "404", description = "Project or session not found / unauthorized")
    @ApiResponse(responseCode = "503", description = "Agent feature disabled")
    @PostMapping(value = "/{sessionId}/turns", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter runTurn(
            @AuthenticationPrincipal ScenemillPrincipal principal,
            @PathVariable String sessionId,
            @Valid @RequestBody TurnRequest request
    ) {
        if (!props.isAgentEnabled()) {
            throw new AgentDisabledException();
        }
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
                "maxWallClockMs", props.effectiveTurnTimeoutSeconds() * 1000
        ));

        SseEmitter emitter = new SseEmitter(props.effectiveTurnTimeoutSeconds() * 1000 + 10_000L);
        workerClient.streamTurnNdjson(workerPayload).subscribe(
                line -> {
                    if (line == null || line.isBlank()) return;
                    try {
                        emitter.send(SseEmitter.event().name("agent").data(line));
                    } catch (IOException ex) {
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

    @Operation(summary = "Cooperatively cancel an active turn on a session")
    @ApiResponse(responseCode = "200", description = "Turn cancelled synchronously or already idle")
    @ApiResponse(responseCode = "202", description = "Cancellation persisted for async multi-replica delivery")
    @ApiResponse(responseCode = "404", description = "Session not found or project unauthorized")
    @PostMapping("/{sessionId}/cancel")
    public ResponseEntity<CancelTurnResponse> cancelTurn(
            @AuthenticationPrincipal ScenemillPrincipal principal,
            @PathVariable String sessionId
    ) {
        var snapshot = persistenceService.statSession(principal.tenantId(), sessionId)
                .orElseThrow(() -> new ProjectAccessDeniedException(sessionId));
        if (!principal.canAccessProject(snapshot.projectId())) {
            throw new ProjectAccessDeniedException(snapshot.projectId());
        }

        var activeLease = persistenceService.findActiveLease(principal.tenantId(), sessionId);
        if (activeLease.isEmpty()) {
            return ResponseEntity.ok(new CancelTurnResponse(false, "ALREADY_IDLE", sessionId, null));
        }

        var outcome = workerClient.cancelSession(sessionId);
        if (outcome.cancelled()) {
            return ResponseEntity.ok(new CancelTurnResponse(true, "CANCELLED", sessionId, activeLease.get().ownerWorkerId()));
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(new CancelTurnResponse(false, "CANCEL_REQUESTED_ASYNC", sessionId, activeLease.get().ownerWorkerId()));
    }

    @Operation(summary = "Replay durable session events starting from a sequence offset")
    @ApiResponse(responseCode = "200", description = "Durable events returned")
    @ApiResponse(responseCode = "404", description = "Session not found or project unauthorized")
    @GetMapping("/{sessionId}/events")
    public ResponseEntity<ReplayEventsResponse> replayEvents(
            @AuthenticationPrincipal ScenemillPrincipal principal,
            @PathVariable String sessionId,
            @RequestParam(defaultValue = "0") int afterSeq
    ) {
        var snapshot = persistenceService.statSession(principal.tenantId(), sessionId)
                .orElseThrow(() -> new ProjectAccessDeniedException(sessionId));
        if (!principal.canAccessProject(snapshot.projectId())) {
            throw new ProjectAccessDeniedException(snapshot.projectId());
        }
        var events = persistenceService.readEvents(principal.tenantId(), sessionId, afterSeq, 1000);
        return ResponseEntity.ok(new ReplayEventsResponse(sessionId, events));
    }

    @ExceptionHandler(ProjectAccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDenied() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("NOT_FOUND", "Session or project not found"));
    }

    @ExceptionHandler(AgentDisabledException.class)
    public ResponseEntity<ErrorResponse> handleDisabled() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorResponse("AGENT_DISABLED", "Cloud agent is currently disabled"));
    }

    private List<String> resolveDomainsForPreset(String preset) {
        if ("storyboard_director".equals(preset)) {
            return List.of("storyboard", "character");
        }
        return List.of("script", "character");
    }

    static class ProjectAccessDeniedException extends RuntimeException {
        ProjectAccessDeniedException(String target) {
            super("Unauthorized: " + target);
        }
    }

    static class AgentDisabledException extends RuntimeException {
        AgentDisabledException() {
            super("Agent feature disabled");
        }
    }
}
