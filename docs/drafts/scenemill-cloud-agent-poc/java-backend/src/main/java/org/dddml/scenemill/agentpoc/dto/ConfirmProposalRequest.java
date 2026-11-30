package org.dddml.scenemill.agentpoc.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

@Schema(description = "Explicit human confirmation payload for a persisted Tier 2 action proposal")
public record ConfirmProposalRequest(
        @Schema(description = "Optional exact decimal credits displayed to the user prior to confirmation; triggers price-increase guard if authoritative quote exceeds this value", example = "35.0000")
        BigDecimal displayedEstimatedCredits
) {
}
