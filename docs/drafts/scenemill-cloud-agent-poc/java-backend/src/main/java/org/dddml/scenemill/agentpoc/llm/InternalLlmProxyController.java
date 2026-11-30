package org.dddml.scenemill.agentpoc.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Internal OpenAI-compatible LLM Proxy (`/internal/agent/llm/v1/chat/completions`).
 *
 * Bridges DSH Worker's `scenemill-proxy` adapter into SceneMill's unified LLM routing
 * and billing boundary so upstream provider API keys never enter the Node worker container.
 * In PoC mode, validates the short-lived delegated JWT, streams OpenAI-compatible SSE
 * chunks, and emits a structured billing-outbox placeholder log.
 */
@RestController
@RequestMapping("/internal/agent/llm")
public class InternalLlmProxyController {

    private static final Logger log = LoggerFactory.getLogger(InternalLlmProxyController.class);

    private final DelegatedTokenService tokenService;
    private final ObjectMapper objectMapper;

    public InternalLlmProxyController(DelegatedTokenService tokenService, ObjectMapper objectMapper) {
        this.tokenService = tokenService;
        this.objectMapper = objectMapper;
    }

    @PostMapping(value = "/v1/chat/completions", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> chatCompletions(
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestBody Map<String, Object> request
    ) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(out -> out.write("{\"error\":\"Missing delegated Bearer token\"}".getBytes(StandardCharsets.UTF_8)));
        }

        DelegatedTokenService.DelegatedClaims claims;
        try {
            claims = tokenService.verify(authHeader.substring("Bearer ".length()).trim());
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(out -> out.write(("{\"error\":\"Invalid delegated token\"}").getBytes(StandardCharsets.UTF_8)));
        }

        String model = String.valueOf(request.getOrDefault("model", "deepseek-chat"));
        if ("force-502-model".equals(model)) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(out -> out.write("{\"error\":\"Simulated upstream LLM 502 error\"}".getBytes(StandardCharsets.UTF_8)));
        }

        log.info("BillingOutboxPlaceholder: tenant={} user={} project={} session={} model={}",
                claims.tenantId(), claims.userId(), claims.projectId(), claims.sessionId(), model);

        String reply = String.format(
                "已通过 SceneMill 内网 LLM 代理响应（tenant=%s, project=%s, model=%s）。",
                claims.tenantId(), claims.projectId(), model
        );

        StreamingResponseBody body = outputStream -> {
            List<String> parts = List.of(reply.substring(0, Math.min(18, reply.length())),
                    reply.length() > 18 ? reply.substring(18) : "");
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
        };

        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(body);
    }
}
