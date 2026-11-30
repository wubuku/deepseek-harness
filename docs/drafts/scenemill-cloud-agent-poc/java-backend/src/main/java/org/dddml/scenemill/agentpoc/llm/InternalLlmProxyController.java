package org.dddml.scenemill.agentpoc.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import reactor.netty.http.HttpProtocol;
import reactor.netty.http.client.HttpClient;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Internal OpenAI-compatible HTTP/1.1 streaming LLM Proxy (`/internal/agent/llm/v1/chat/completions`).
 *
 * - Authenticated at the Spring Security filter layer by `DelegatedJwtAuthenticationFilter` (`ROLE_DELEGATED_AGENT`)
 * - Enforces `ModelCatalog` whitelist (rejects unregistered model IDs with 400 MODEL_NOT_ALLOWED)
 * - Uses explicit HTTP/1.1 WebClient (no implicit POST retry/redirect) when upstream URL+API key are configured,
 *   or deterministic offline SSE stream when unconfigured
 * - Records durable token usage & credits (`100 credits = 1 CNY`) into `agent_llm_usage_ledger` outside any DB tx
 */
@RestController
@RequestMapping("/internal/agent/llm")
public class InternalLlmProxyController {

    private static final Logger log = LoggerFactory.getLogger(InternalLlmProxyController.class);

    private final ModelCatalog modelCatalog;
    private final LlmUsageLedgerService usageLedgerService;
    private final AgentPocProperties props;
    private final ObjectMapper objectMapper;
    private final WebClient upstreamWebClient;

    public InternalLlmProxyController(
            ModelCatalog modelCatalog,
            LlmUsageLedgerService usageLedgerService,
            AgentPocProperties props,
            ObjectMapper objectMapper
    ) {
        this.modelCatalog = modelCatalog;
        this.usageLedgerService = usageLedgerService;
        this.props = props;
        this.objectMapper = objectMapper;
        HttpClient http1Client = HttpClient.create()
                .protocol(HttpProtocol.HTTP11)
                .followRedirect(false)
                .responseTimeout(Duration.ofSeconds(60));
        this.upstreamWebClient = WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(http1Client))
                .build();
    }

    @PostMapping(value = "/v1/chat/completions", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> chatCompletions(
            @AuthenticationPrincipal DelegatedTokenService.DelegatedClaims claims,
            @RequestBody Map<String, Object> request
    ) {
        if (claims == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(out -> out.write("{\"code\":\"UNAUTHORIZED\",\"message\":\"Missing delegated JWT\"}".getBytes(StandardCharsets.UTF_8)));
        }

        String model = String.valueOf(request.getOrDefault("model", "deepseek-chat"));
        if (!modelCatalog.isAllowedLlmModel(model)) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(out -> out.write(("{\"code\":\"MODEL_NOT_ALLOWED\",\"message\":\"Unregistered model: " + model + "\"}")
                            .getBytes(StandardCharsets.UTF_8)));
        }
        if ("force-502-model".equals(model)) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(out -> out.write("{\"code\":\"UPSTREAM_ERROR\",\"message\":\"Simulated upstream LLM 502 error\"}".getBytes(StandardCharsets.UTF_8)));
        }

        boolean useRealUpstream = props.llmUpstreamBaseUrl() != null && !props.llmUpstreamBaseUrl().isBlank()
                && props.llmUpstreamApiKey() != null && !props.llmUpstreamApiKey().isBlank();

        if (useRealUpstream) {
            return proxyToRealUpstream(claims, model, request);
        }
        return streamDeterministicMock(claims, model, request);
    }

    private ResponseEntity<StreamingResponseBody> proxyToRealUpstream(
            DelegatedTokenService.DelegatedClaims claims,
            String model,
            Map<String, Object> request
    ) {
        Map<String, Object> upstreamReq = new LinkedHashMap<>(request);
        upstreamReq.put("model", model);
        upstreamReq.put("stream", true);
        upstreamReq.put("stream_options", Map.of("include_usage", true));

        String url = props.llmUpstreamBaseUrl().replaceAll("/+$", "") + "/v1/chat/completions";
        StreamingResponseBody body = outputStream -> {
            AtomicInteger promptTokens = new AtomicInteger(0);
            AtomicInteger completionTokens = new AtomicInteger(0);
            try {
                upstreamWebClient.post()
                        .uri(url)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + props.llmUpstreamApiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .bodyValue(upstreamReq)
                        .retrieve()
                        .bodyToFlux(String.class)
                        .doOnNext(chunk -> {
                            try {
                                String line = chunk.startsWith("data:") ? chunk : ("data: " + chunk);
                                outputStream.write((line + "\n\n").getBytes(StandardCharsets.UTF_8));
                                outputStream.flush();
                                parseUsageIfPresent(line, promptTokens, completionTokens);
                            } catch (Exception ex) {
                                throw new RuntimeException(ex);
                            }
                        })
                        .blockLast(Duration.ofSeconds(props.effectiveTurnTimeoutSeconds()));
            } finally {
                recordLedgerBestEffort(claims, model, promptTokens.get(), completionTokens.get());
            }
        };

        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(body);
    }

    private ResponseEntity<StreamingResponseBody> streamDeterministicMock(
            DelegatedTokenService.DelegatedClaims claims,
            String model,
            Map<String, Object> request
    ) {
        String reply = String.format(
                "已通过 SceneMill 内网 LLM 代理响应（tenant=%s, project=%s, model=%s）。",
                claims.tenantId(), claims.projectId(), model
        );

        StreamingResponseBody body = outputStream -> {
            List<String> parts = List.of(
                    reply.substring(0, Math.min(18, reply.length())),
                    reply.length() > 18 ? reply.substring(18) : ""
            );
            for (String part : parts) {
                if (part.isEmpty()) continue;
                String chunkJson = objectMapper.writeValueAsString(Map.of(
                        "id", "chatcmpl-poc",
                        "object", "chat.completion.chunk",
                        "model", model,
                        "choices", List.of(Map.of("index", 0, "delta", Map.of("content", part)))
                ));
                outputStream.write(("data: " + chunkJson + "\n\n").getBytes(StandardCharsets.UTF_8));
                outputStream.flush();
            }
            outputStream.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            outputStream.flush();

            int estPrompt = Math.max(64, String.valueOf(request.getOrDefault("messages", "")).length() / 3);
            int estCompletion = Math.max(32, reply.length());
            recordLedgerBestEffort(claims, model, estPrompt, estCompletion);
        };

        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(body);
    }

    private void parseUsageIfPresent(String line, AtomicInteger promptTokens, AtomicInteger completionTokens) {
        if (!line.startsWith("data:")) return;
        String payload = line.substring(5).trim();
        if (payload.isEmpty() || "[DONE]".equals(payload)) return;
        try {
            JsonNode root = objectMapper.readTree(payload);
            JsonNode usage = root.get("usage");
            if (usage != null && usage.isObject()) {
                if (usage.has("prompt_tokens")) promptTokens.set(usage.get("prompt_tokens").asInt(0));
                if (usage.has("completion_tokens")) completionTokens.set(usage.get("completion_tokens").asInt(0));
            }
        } catch (Exception ignored) {
            // Non-usage chunk
        }
    }

    private void recordLedgerBestEffort(
            DelegatedTokenService.DelegatedClaims claims,
            String model,
            int promptTokens,
            int completionTokens
    ) {
        if (usageLedgerService == null) return;
        try {
            BigDecimal credits = modelCatalog.calculateLlmCredits(model, promptTokens, completionTokens);
            usageLedgerService.recordUsage(
                    claims.tenantId(), claims.projectId(), claims.sessionId(), claims.userId(),
                    model, promptTokens, completionTokens, credits
            );
        } catch (Exception ex) {
            log.warn("Failed to record LLM usage ledger for tenant={} session={}: {}",
                    claims.tenantId(), claims.sessionId(), ex.getMessage());
        }
    }
}
