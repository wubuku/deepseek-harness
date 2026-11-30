package org.dddml.scenemill.agentpoc.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Request payload to execute a single agent turn on a session")
public record TurnRequest(
        @Schema(description = "SceneMill project identifier authorized for the caller", example = "proj-demo-001", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank String projectId,

        @Schema(description = "Agent tool preset controlling allowed MCP domains", example = "script_copilot", allowableValues = {"script_copilot", "storyboard_director"})
        String preset,

        @Schema(description = "User prompt text for this turn", example = "检查本项目的角色设定", requiredMode = Schema.RequiredMode.REQUIRED)
        @NotBlank @Size(max = 32768) String text,

        @Schema(description = "Optional registered LLM provider adapter id", example = "scenemill-proxy")
        String provider,

        @Schema(description = "Optional registered public model id from SceneMill ModelCatalog", example = "deepseek-chat")
        String model
) {
}
