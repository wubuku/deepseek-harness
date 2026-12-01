package org.dddml.scenemill.agentpoc.orchestrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.dddml.scenemill.agentpoc.dto.CancelTurnResponse;
import org.dddml.scenemill.agentpoc.dto.ErrorResponse;
import org.dddml.scenemill.agentpoc.dto.ReplayEventsResponse;
import org.dddml.scenemill.agentpoc.dto.TurnRequest;
import org.dddml.scenemill.agentpoc.llm.ModelCatalog;
import org.dddml.scenemill.agentpoc.persistence.AgentPersistenceService;
import org.dddml.scenemill.agentpoc.tenant.ScenemillPrincipal;
import org.slf4j.MDC;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Frontend-facing BFF Controller for SceneMill web-studio / circle-web-app.
 *
 * - Enforces ScenemillPrincipal + project ACL across EVERY endpoint (404 on unauthorized project)
 * - Enforces kill-switch (`agent-poc.enabled`), model whitelist, tenant concurrency & daily credits budget
 * - Persists cooperative multi-replica cancellation before best-effort direct Worker cancel
 * - Emits SSE frames with durable `id: <seq>` and provides Replay-then-Tail reconnect (`GET /stream`)
 */
@RestController
@RequestMapping("/api/agent/sessions")
public class AgentSessionController {

    private final DshWorkerClient workerClient;
    private final DelegatedTokenService tokenService;
    private final AgentPersistenceService persistenceService;
    private final TurnRateLimitAndBudgetGuard rateLimitAndBudgetGuard;
    private final SessionStreamBroadcaster streamBroadcaster;
    private final ModelCatalog modelCatalog;
    private final ObjectMapper objectMapper;
    private final AgentPocProperties props;

    public AgentSessionController(
            DshWorkerClient workerClient,
            DelegatedTokenService tokenService,
            AgentPersistenceService persistenceService,
            TurnRateLimitAndBudgetGuard rateLimitAndBudgetGuard,
            SessionStreamBroadcaster streamBroadcaster,
            ModelCatalog modelCatalog,
            ObjectMapper objectMapper,
            AgentPocProperties props
    ) {
        this.workerClient = workerClient;
        this.tokenService = tokenService;
        this.persistenceService = persistenceService;
        this.rateLimitAndBudgetGuard = rateLimitAndBudgetGuard;
        this.streamBroadcaster = streamBroadcaster;
        this.modelCatalog = modelCatalog;
        this.objectMapper = objectMapper;
        this.props = props;
    }

    @Operation(summary = "Execute a single agent turn and stream NDJSON frames as SSE with durable seq IDs")
    @ApiResponse(responseCode = "200", description = "SSE event stream started")
    @ApiResponse(responseCode = "400", description = "Unregistered model ID")
    @ApiResponse(responseCode = "404", description = "Project or session not found / unauthorized")
    @ApiResponse(responseCode = "429", description = "Tenant concurrency limit or daily credits budget exceeded")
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
        if (request.model() != null && !request.model().isBlank() && !modelCatalog.isAllowedLlmModel(request.model())) {
            throw new ModelNotAllowedException(request.model());
        }

        // Prevent cross-project session reuse within the same tenant
        var existing = persistenceService.statSession(principal.tenantId(), sessionId);
        if (existing.isPresent() && !existing.get().projectId().equals(request.projectId())) {
            throw new ProjectAccessDeniedException(request.projectId());
        }

        TurnRateLimitAndBudgetGuard.TurnSlot concurrencySlot =
                rateLimitAndBudgetGuard.acquireSlotOrThrow(principal.tenantId());

        // The slot must be released exactly once no matter how this Turn ends:
        // Worker stream complete/error, subscription cancellation, SSE lifecycle
        // events, or a synchronous failure before the stream starts. A leaked
        // slot would 429 the tenant forever.
        AtomicBoolean slotReleased = new AtomicBoolean(false);
        Runnable releaseSlotOnce = () -> {
            if (slotReleased.compareAndSet(false, true)) {
                concurrencySlot.close();
            }
        };

        SseEmitter emitter;
        try {
            List<String> allowedDomains = resolveDomainsForPreset(request.preset());
            String delegatedToken = tokenService.issueTurnToken(principal, request.projectId(), sessionId, allowedDomains);
            String requestId = MDC.get("requestId");
            if (requestId == null || requestId.isBlank()) {
                requestId = "req_" + UUID.randomUUID().toString().substring(0, 8);
            }

            Map<String, Object> workerPayload = new LinkedHashMap<>();
            workerPayload.put("requestId", requestId);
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

            emitter = new SseEmitter(props.effectiveTurnTimeoutSeconds() * 1000 + 10_000L);

            String tenantId = principal.tenantId();
            // The slot belongs to the Worker stream, not to the SSE response:
            // a browser that disconnects early must not free capacity while the
            // Turn still runs. doFinally fires exactly once for complete, error,
            // or cancellation; the synchronous catch below covers failures before
            // subscription, so no emitter lifecycle hook is needed.
            workerClient.streamTurnNdjson(workerPayload)
                    .doFinally(signal -> releaseSlotOnce.run())
                    .subscribe(
                            line -> {
                                if (line == null || line.isBlank()) return;
                                FrameMeta meta = extractFrameMeta(line);
                                streamBroadcaster.publish(tenantId, sessionId, meta.seq(), line, meta.terminal());
                                try {
                                    SseEmitter.SseEventBuilder ev = SseEmitter.event().name("agent").data(line);
                                    if (meta.seq() != null) {
                                        ev.id(String.valueOf(meta.seq()));
                                    }
                                    emitter.send(ev);
                                } catch (IOException ex) {
                                    // Browser disconnected; Worker turn keeps running durably in PG
                                    emitter.complete();
                                }
                            },
                            err -> {
                                String errJson = "{\"type\":\"turn_error\",\"sessionId\":\"" + sessionId
                                        + "\",\"code\":\"WORKER_UNAVAILABLE\",\"message\":\"DSH Worker stream closed before Turn finished; durable events can be replayed\"}";
                                streamBroadcaster.publish(tenantId, sessionId, null, errJson, true);
                                try {
                                    emitter.send(SseEmitter.event().name("agent").data(errJson));
                                } catch (IOException ignored) {
                                    // Browser is already gone.
                                }
                                emitter.complete();
                            },
                            () -> {
                                emitter.complete();
                            }
                    );
        } catch (RuntimeException ex) {
            releaseSlotOnce.run();
            throw ex;
        }
        return emitter;
    }

    @Operation(summary = "Cooperatively cancel an active turn across single or multiple Worker replicas")
    @ApiResponse(responseCode = "200", description = "Turn cancelled synchronously or already idle")
    @ApiResponse(responseCode = "202", description = "Cancellation flag persisted in PG for async Worker delivery")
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

        // Persist cooperative cancel flag on active lease first so any replica sees it on heartbeat
        var markedLease = persistenceService.requestCancel(principal.tenantId(), sessionId);
        if (markedLease.isEmpty()) {
            return ResponseEntity.ok(new CancelTurnResponse(false, "ALREADY_IDLE", sessionId, null));
        }

        // Best-effort direct Worker cancel outside DB transaction
        var outcome = workerClient.cancelSession(sessionId);
        if (outcome.cancelled()) {
            return ResponseEntity.ok(new CancelTurnResponse(true, "CANCELLED", sessionId, markedLease.get().ownerWorkerId()));
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(new CancelTurnResponse(false, "CANCEL_REQUESTED_ASYNC", sessionId, markedLease.get().ownerWorkerId()));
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

    @Operation(summary = "Replay durable events after seq and tail live SSE frames if a turn is active")
    @ApiResponse(responseCode = "200", description = "Replay-then-Tail SSE stream started")
    @ApiResponse(responseCode = "404", description = "Session not found or project unauthorized")
    @GetMapping(value = "/{sessionId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamSession(
            @AuthenticationPrincipal ScenemillPrincipal principal,
            @PathVariable String sessionId,
            @RequestParam(required = false) Integer afterSeq,
            @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId
    ) {
        var snapshot = persistenceService.statSession(principal.tenantId(), sessionId)
                .orElseThrow(() -> new ProjectAccessDeniedException(sessionId));
        if (!principal.canAccessProject(snapshot.projectId())) {
            throw new ProjectAccessDeniedException(snapshot.projectId());
        }

        int startSeq = resolveStartSeq(afterSeq, lastEventId);
        SseEmitter emitter = new SseEmitter(props.effectiveTurnTimeoutSeconds() * 1000 + 10_000L);
        AtomicInteger maxSentSeq = new AtomicInteger(startSeq - 1);

        try {
            var durableEvents = persistenceService.readEvents(principal.tenantId(), sessionId, startSeq, 1000);
            for (Map<String, Object> evt : durableEvents) {
                int seq = evt.get("seq") instanceof Number n ? n.intValue() : -1;
                SseEmitter.SseEventBuilder builder = SseEmitter.event()
                        .name("replay")
                        .data(objectMapper.writeValueAsString(evt));
                if (seq >= 0) {
                    builder.id(String.valueOf(seq));
                    maxSentSeq.set(Math.max(maxSentSeq.get(), seq));
                }
                emitter.send(builder);
            }
        } catch (IOException ex) {
            emitter.complete();
            return emitter;
        }

        // If no active lease, replay is complete -> close cleanly
        if (persistenceService.findActiveLease(principal.tenantId(), sessionId).isEmpty()) {
            emitter.complete();
            return emitter;
        }

        // Otherwise tail live frames deduplicated by seq until terminal frame
        AutoCloseable subscription = streamBroadcaster.subscribe(principal.tenantId(), sessionId, frame -> {
            if (frame.seq() != null && frame.seq() <= maxSentSeq.get()) {
                return;
            }
            try {
                SseEmitter.SseEventBuilder ev = SseEmitter.event().name("agent").data(frame.rawJson());
                if (frame.seq() != null) {
                    ev.id(String.valueOf(frame.seq()));
                    maxSentSeq.set(frame.seq());
                }
                emitter.send(ev);
                if (frame.terminal()) {
                    emitter.complete();
                }
            } catch (IOException ex) {
                emitter.complete();
            }
        });

        Runnable cleanup = () -> {
            try {
                subscription.close();
            } catch (Exception ignored) {
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());
        return emitter;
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

    @ExceptionHandler(ModelNotAllowedException.class)
    public ResponseEntity<ErrorResponse> handleModelNotAllowed(ModelNotAllowedException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorResponse("MODEL_NOT_ALLOWED", ex.getMessage()));
    }

    @ExceptionHandler(TurnRateLimitAndBudgetGuard.RateLimitExceededException.class)
    public ResponseEntity<ErrorResponse> handleRateLimit(TurnRateLimitAndBudgetGuard.RateLimitExceededException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ErrorResponse("RATE_LIMIT_EXCEEDED", ex.getMessage()));
    }

    @ExceptionHandler(TurnRateLimitAndBudgetGuard.BudgetExceededException.class)
    public ResponseEntity<ErrorResponse> handleBudgetExceeded(TurnRateLimitAndBudgetGuard.BudgetExceededException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ErrorResponse("BUDGET_EXCEEDED", ex.getMessage()));
    }

    private int resolveStartSeq(Integer afterSeq, String lastEventId) {
        if (afterSeq != null && afterSeq >= 0) {
            return afterSeq;
        }
        if (lastEventId != null && !lastEventId.isBlank()) {
            try {
                return Math.max(0, Integer.parseInt(lastEventId.trim()) + 1);
            } catch (NumberFormatException ignored) {
            }
        }
        return 0;
    }

    private FrameMeta extractFrameMeta(String line) {
        try {
            JsonNode node = objectMapper.readTree(line);
            Integer seq = node.has("seq") && node.get("seq").isInt() ? node.get("seq").asInt() : null;
            String type = node.has("type") ? node.get("type").asText("") : "";
            boolean terminal = "turn_ended".equals(type) || "turn_error".equals(type);
            return new FrameMeta(seq, terminal);
        } catch (Exception ex) {
            return new FrameMeta(null, false);
        }
    }

    private List<String> resolveDomainsForPreset(String preset) {
        if ("storyboard_director".equals(preset)) {
            return List.of("storyboard", "character");
        }
        return List.of("script", "character");
    }

    private record FrameMeta(Integer seq, boolean terminal) {}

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

    static class ModelNotAllowedException extends RuntimeException {
        ModelNotAllowedException(String model) {
            super("Unregistered model: " + model);
        }
    }
}
