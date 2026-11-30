package org.dddml.scenemill.agentpoc.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Outcome of a cooperative turn cancellation request")
public record CancelTurnResponse(
        @Schema(description = "Whether the turn was cancelled synchronously on the owning worker")
        boolean cancelled,

        @Schema(description = "Structured cancellation state", allowableValues = {"CANCELLED", "CANCEL_REQUESTED_ASYNC", "ALREADY_IDLE"})
        String status,

        @Schema(description = "Target session identifier")
        String sessionId,

        @Schema(description = "Worker replica ID holding the lease, if active")
        String ownerWorkerId
) {
}
