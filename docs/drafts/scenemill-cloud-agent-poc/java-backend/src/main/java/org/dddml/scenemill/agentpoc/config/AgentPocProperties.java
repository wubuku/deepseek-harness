package org.dddml.scenemill.agentpoc.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

@ConfigurationProperties(prefix = "agent-poc")
public record AgentPocProperties(
        String workerBaseUrl,
        String internalSecret,
        String previousInternalSecret,
        String jwtSecretBase64,
        String userJwtSecretBase64,
        String publicMcpUrl,
        String llmProxyUrl,
        String llmUpstreamBaseUrl,
        String llmUpstreamApiKey,
        long delegatedTokenTtlSeconds,
        long leaseTtlSeconds,
        long turnTimeoutSeconds,
        boolean enabled,
        int maxConcurrentTurnsPerTenant,
        BigDecimal dailyCreditsLimitPerTenant,
        boolean allowDevDefaults
) {
    public boolean isAgentEnabled() {
        return enabled;
    }

    public int effectiveMaxConcurrentTurnsPerTenant() {
        return maxConcurrentTurnsPerTenant > 0 ? maxConcurrentTurnsPerTenant : 5;
    }

    public BigDecimal effectiveDailyCreditsLimitPerTenant() {
        return (dailyCreditsLimitPerTenant != null && dailyCreditsLimitPerTenant.signum() > 0)
                ? dailyCreditsLimitPerTenant
                : new BigDecimal("10000.0000");
    }

    public long effectiveLeaseTtlSeconds() {
        return leaseTtlSeconds > 0 ? leaseTtlSeconds : 30;
    }

    public long effectiveTurnTimeoutSeconds() {
        return turnTimeoutSeconds > 0 ? turnTimeoutSeconds : 120;
    }

    public long effectiveDelegatedTokenTtlSeconds() {
        return delegatedTokenTtlSeconds > 0 ? delegatedTokenTtlSeconds : 300;
    }
}
