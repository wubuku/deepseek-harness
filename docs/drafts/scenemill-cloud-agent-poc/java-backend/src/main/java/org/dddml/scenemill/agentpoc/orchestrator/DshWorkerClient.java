package org.dddml.scenemill.agentpoc.orchestrator;

import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Map;

/**
 * Non-blocking HTTP/NDJSON client from Java Spring Boot Control Plane to the
 * stripped headless DSH Worker container (`scenemill-dsh-worker`).
 *
 * Always invoked OUTSIDE any Spring `@Transactional` boundary (SceneMill Redline #2).
 */
@Component
public class DshWorkerClient {

    private final WebClient webClient;
    private final AgentPocProperties props;

    public DshWorkerClient(WebClient.Builder webClientBuilder, AgentPocProperties props) {
        this.props = props;
        this.webClient = webClientBuilder
                .baseUrl(props.workerBaseUrl())
                .defaultHeader("X-Internal-Worker-Secret", props.internalSecret())
                .build();
    }

    public Flux<String> streamTurnNdjson(Map<String, Object> turnPayload) {
        long timeoutSec = props.effectiveTurnTimeoutSeconds();
        String requestId = org.slf4j.MDC.get("requestId");
        var reqSpec = webClient.post()
                .uri("/internal/v1/turns")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_NDJSON);
        if (requestId != null && !requestId.isBlank()) {
            reqSpec.header("X-Request-Id", requestId);
        }
        return reqSpec
                .bodyValue(turnPayload)
                .retrieve()
                .bodyToFlux(String.class)
                .timeout(Duration.ofSeconds(timeoutSec));
    }

    public CancelOutcome cancelSession(String sessionId) {
        return webClient.post()
                .uri("/internal/v1/sessions/{sessionId}/cancel", sessionId)
                .exchangeToMono(response -> {
                    if (response.statusCode().is2xxSuccessful()) {
                        return response.bodyToMono(new ParameterizedTypeReference<Map<String, Object>>() {})
                                .map(body -> new CancelOutcome(true, "CANCELLED", body));
                    }
                    if (response.statusCode().value() == HttpStatus.NOT_FOUND.value()) {
                        return Mono.just(new CancelOutcome(false, "NOT_ON_THIS_WORKER", Map.of()));
                    }
                    return Mono.just(new CancelOutcome(false, "WORKER_ERROR", Map.of("httpStatus", response.statusCode().value())));
                })
                .timeout(Duration.ofSeconds(15))
                .onErrorReturn(new CancelOutcome(false, "WORKER_UNREACHABLE", Map.of()))
                .block();
    }

    public Map<String, Object> workerHealth() {
        return webClient.get()
                .uri("/internal/v1/health")
                .retrieve()
                .bodyToMono(new ParameterizedTypeReference<Map<String, Object>>() {})
                .timeout(Duration.ofSeconds(5))
                .block();
    }

    public record CancelOutcome(boolean cancelled, String status, Map<String, Object> body) {}
}
