package org.dddml.scenemill.agentpoc.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Standard structured error envelope")
public record ErrorResponse(
        @Schema(description = "Machine-readable error code", example = "NOT_FOUND")
        String code,

        @Schema(description = "Human-readable error description")
        String message
) {
}
