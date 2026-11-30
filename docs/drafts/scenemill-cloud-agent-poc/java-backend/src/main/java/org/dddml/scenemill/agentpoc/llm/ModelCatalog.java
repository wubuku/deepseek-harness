package org.dddml.scenemill.agentpoc.llm;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/**
 * Authoritative model whitelist and pricing catalog aligned with SceneMill billing redline:
 * `100 credits = 1 CNY`.
 *
 * Neither frontend requests nor LLM tool arguments may bypass this catalog or inject
 * arbitrary provider names or prices.
 */
@Component
public class ModelCatalog {

    public record LlmPricing(String publicModelId, BigDecimal creditsPer1kPromptTokens, BigDecimal creditsPer1kCompletionTokens) {}
    public record VideoPricing(String publicModelId, BigDecimal creditsPerSecond) {}

    private static final Map<String, LlmPricing> LLM_MODELS = Map.of(
            "deepseek-chat", new LlmPricing("deepseek-chat", new BigDecimal("0.2000"), new BigDecimal("0.8000")),
            "deepseek-reasoner", new LlmPricing("deepseek-reasoner", new BigDecimal("0.4000"), new BigDecimal("1.6000")),
            "scenemill-scripted-v1", new LlmPricing("scenemill-scripted-v1", new BigDecimal("0.0100"), new BigDecimal("0.0100")),
            "force-502-model", new LlmPricing("force-502-model", BigDecimal.ZERO, BigDecimal.ZERO)
    );

    private static final Map<String, VideoPricing> VIDEO_MODELS = Map.of(
            "seedance-2.0-pro", new VideoPricing("seedance-2.0-pro", new BigDecimal("8.0000")),
            "seedance-2.0-lite", new VideoPricing("seedance-2.0-lite", new BigDecimal("4.0000"))
    );

    public boolean isAllowedLlmModel(String publicModelId) {
        return publicModelId != null && LLM_MODELS.containsKey(publicModelId);
    }

    public BigDecimal calculateLlmCredits(String publicModelId, int promptTokens, int completionTokens) {
        LlmPricing pricing = LLM_MODELS.get(publicModelId);
        if (pricing == null) {
            throw new IllegalArgumentException("Unregistered LLM model: " + publicModelId);
        }
        BigDecimal promptCost = pricing.creditsPer1kPromptTokens()
                .multiply(BigDecimal.valueOf(Math.max(promptTokens, 0)))
                .divide(BigDecimal.valueOf(1000), 4, RoundingMode.HALF_UP);
        BigDecimal completionCost = pricing.creditsPer1kCompletionTokens()
                .multiply(BigDecimal.valueOf(Math.max(completionTokens, 0)))
                .divide(BigDecimal.valueOf(1000), 4, RoundingMode.HALF_UP);
        return promptCost.add(completionCost).setScale(4, RoundingMode.HALF_UP);
    }

    /**
     * Authoritative video proposal quote (100 credits = 1 CNY).
     * Never trusts `estimatedCredits` supplied by LLM tool arguments.
     */
    public BigDecimal calculateVideoCredits(String publicModelId, int durationSeconds) {
        VideoPricing pricing = VIDEO_MODELS.getOrDefault(
                publicModelId,
                new VideoPricing("seedance-2.0-pro", new BigDecimal("8.0000"))
        );
        int boundedSeconds = Math.max(1, Math.min(durationSeconds, 15));
        return pricing.creditsPerSecond()
                .multiply(BigDecimal.valueOf(boundedSeconds))
                .setScale(4, RoundingMode.HALF_UP);
    }
}
