package org.dddml.scenemill.agentpoc.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

@Schema(description = "Result of confirming and executing a Tier 2 action proposal")
public record ConfirmProposalResponse(
        @Schema(description = "Persisted proposal identifier")
        String proposalId,

        @Schema(description = "Terminal or conflict status", allowableValues = {"EXECUTED", "FAILED", "ALREADY_PROCESSED"})
        String status,

        @Schema(description = "Created downstream task identifier when EXECUTED")
        String targetTaskId,

        @Schema(description = "Authoritative credits quote evaluated at confirmation time")
        BigDecimal authoritativeCredits,

        @Schema(description = "Structured error code when FAILED or rejected")
        String errorCode
) {
}
