package org.dddml.scenemill.agentpoc.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

import java.util.Arrays;
import java.util.Base64;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Startup fail-fast security & configuration gate.
 *
 * Runs at ApplicationEnvironmentPreparedEvent (before DataSource, Flyway, or Tomcat binds any port).
 * Fail-closed by default for every non-`test` profile: rejects missing, short, or `poc-` placeholder secrets.
 */
public class AgentConfigEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final int MIN_SECRET_LENGTH = 24;
    static final int MIN_JWT_KEY_BYTES = 32;

    @Override
    public int getOrder() {
        return ConfigDataEnvironmentPostProcessor.ORDER + 1;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Set<String> activeProfiles = Arrays.stream(environment.getActiveProfiles())
                .map(String::toLowerCase)
                .collect(Collectors.toSet());

        if (activeProfiles.contains("test")) {
            return;
        }

        boolean allowDevDefaults = Boolean.parseBoolean(
                environment.getProperty("agent-poc.allow-dev-defaults", "false")
        );
        if (allowDevDefaults && activeProfiles.contains("prod")) {
            throw new IllegalStateException(
                    "agent-poc.allow-dev-defaults=true is forbidden when 'prod' profile is active"
            );
        }

        validateOpaqueSecret(environment, "agent-poc.internal-secret", allowDevDefaults);
        validateBase64Key(environment, "agent-poc.jwt-secret-base64", allowDevDefaults);
        validateBase64Key(environment, "agent-poc.user-jwt-secret-base64", allowDevDefaults);
        validateRequiredUrl(environment, "agent-poc.worker-base-url");
        validateRequiredUrl(environment, "agent-poc.public-mcp-url");
        validateRequiredUrl(environment, "agent-poc.llm-proxy-url");
    }

    private void validateOpaqueSecret(ConfigurableEnvironment env, String key, boolean allowDevDefaults) {
        String value = env.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Required security property '" + key + "' is missing or blank (fail-closed)");
        }
        if (!allowDevDefaults && value.toLowerCase().startsWith("poc-")) {
            throw new IllegalStateException(
                    "Security property '" + key + "' uses a forbidden 'poc-' placeholder value"
            );
        }
        if (value.length() < MIN_SECRET_LENGTH) {
            throw new IllegalStateException(
                    "Security property '" + key + "' must be at least " + MIN_SECRET_LENGTH + " characters"
            );
        }
    }

    private void validateBase64Key(ConfigurableEnvironment env, String key, boolean allowDevDefaults) {
        String value = env.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Required JWT key property '" + key + "' is missing or blank (fail-closed)");
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(value.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("JWT key property '" + key + "' is not valid Base64", ex);
        }
        if (decoded.length < MIN_JWT_KEY_BYTES) {
            throw new IllegalStateException(
                    "JWT key property '" + key + "' must decode to at least " + MIN_JWT_KEY_BYTES + " bytes (256-bit HS256)"
            );
        }
        String asText = new String(decoded);
        if (!allowDevDefaults && asText.toLowerCase().startsWith("poc-")) {
            throw new IllegalStateException(
                    "JWT key property '" + key + "' decodes to a forbidden 'poc-' placeholder value"
            );
        }
    }

    private void validateRequiredUrl(ConfigurableEnvironment env, String key) {
        String value = env.getProperty(key);
        if (value == null || value.isBlank() || (!value.startsWith("http://") && !value.startsWith("https://"))) {
            throw new IllegalStateException("Required internal URL property '" + key + "' must be an http(s) URL");
        }
    }
}
