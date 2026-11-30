package org.dddml.scenemill.agentpoc.orchestrator;

import org.dddml.scenemill.agentpoc.config.AgentPocProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;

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
        long timeoutSec = props.turnTimeoutSeconds() > 0 ? props.turnTimeoutSeconds() : 120;
        return webClient.post()
                .uri("/internal/v1/turns")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_NDJSON)
                .bodyValue(turnPayload)
                .retrieve()
                .bodyToFlux(String.class)
                .timeout(Duration.ofSeconds(timeoutSec));
    }

    public Map<String, Object> cancelSession(String sessionId) {
        return webClient.post()
                .uri("/internal/v1/sessions/{sessionId}/cancel", sessionId)
                .retrieve()
                .bodyToMono(new ParameterizedTypeReference<Map<String, Object>>() {})
                .timeout(Duration.ofSeconds(15))
                .onErrorReturn(Map.of("cancelled", false, "reason", "worker unreachable"))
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
}
