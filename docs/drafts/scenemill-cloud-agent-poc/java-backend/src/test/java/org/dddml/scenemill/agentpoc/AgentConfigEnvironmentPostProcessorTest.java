package org.dddml.scenemill.agentpoc;

import org.dddml.scenemill.agentpoc.config.AgentConfigEnvironmentPostProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Verifies startup fail-fast secret & URL validation using a real StandardEnvironment
 * with default system/env property sources stripped (per SceneMill QUALITY.md EPP rules).
 */
class AgentConfigEnvironmentPostProcessorTest {

    private final AgentConfigEnvironmentPostProcessor processor = new AgentConfigEnvironmentPostProcessor();

    private StandardEnvironment cleanEnv(Map<String, Object> props, String... activeProfiles) {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        env.getPropertySources().addFirst(new MapPropertySource("test-props", props));
        env.setActiveProfiles(activeProfiles);
        return env;
    }

    private Map<String, Object> validProps() {
        Map<String, Object> map = new HashMap<>();
        map.put("agent-poc.internal-secret", "prod-internal-worker-secret-at-least-32-chars");
        map.put("agent-poc.jwt-secret-base64", Base64.getEncoder().encodeToString("prod-delegated-jwt-signing-key-32-bytes!".getBytes()));
        map.put("agent-poc.user-jwt-secret-base64", Base64.getEncoder().encodeToString("prod-user-jwt-signing-key-32-bytes-long!".getBytes()));
        map.put("agent-poc.worker-base-url", "http://scenemill-dsh-worker:3100");
        map.put("agent-poc.public-mcp-url", "http://scenemill-java-backend:18080/mcp");
        map.put("agent-poc.llm-proxy-url", "http://scenemill-java-backend:18080/internal/agent/llm");
        return map;
    }

    @Test
    void passesWhenAllSecretsAndUrlsAreValid() {
        StandardEnvironment env = cleanEnv(validProps());
        assertThatCode(() -> processor.postProcessEnvironment(env, new SpringApplication())).doesNotThrowAnyException();
    }

    @Test
    void failsFastOnDefaultProfileWhenSecretsMissingOrPlaceholder() {
        Map<String, Object> missing = validProps();
        missing.remove("agent-poc.internal-secret");
        assertThatThrownBy(() -> processor.postProcessEnvironment(cleanEnv(missing), new SpringApplication()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("agent-poc.internal-secret");

        Map<String, Object> placeholder = validProps();
        placeholder.put("agent-poc.internal-secret", "poc-internal-shared-secret-change-in-prod");
        assertThatThrownBy(() -> processor.postProcessEnvironment(cleanEnv(placeholder), new SpringApplication()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("poc-");
    }

    @Test
    void rejectsAllowDevDefaultsWhenProdProfileIsActive() {
        Map<String, Object> props = validProps();
        props.put("agent-poc.allow-dev-defaults", "true");
        assertThatThrownBy(() -> processor.postProcessEnvironment(cleanEnv(props, "prod"), new SpringApplication()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("allow-dev-defaults");
    }

    @Test
    void skipsValidationOnlyWhenTestProfileIsActive() {
        StandardEnvironment env = cleanEnv(Map.of(), "test");
        assertThatCode(() -> processor.postProcessEnvironment(env, new SpringApplication())).doesNotThrowAnyException();
    }
}
