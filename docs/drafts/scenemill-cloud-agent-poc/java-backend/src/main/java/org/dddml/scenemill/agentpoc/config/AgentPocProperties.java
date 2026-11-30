package org.dddml.scenemill.agentpoc.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "agent-poc")
public record AgentPocProperties(
        String workerBaseUrl,
        String internalSecret,
        String jwtSecretBase64,
        String publicMcpUrl,
        String llmProxyUrl,
        long delegatedTokenTtlSeconds,
        long leaseTtlSeconds,
        long turnTimeoutSeconds
) {
}
