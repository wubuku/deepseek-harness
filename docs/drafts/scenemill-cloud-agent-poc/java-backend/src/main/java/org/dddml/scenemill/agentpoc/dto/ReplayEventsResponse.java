package org.dddml.scenemill.agentpoc.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

@Schema(description = "Durable session events returned for replay")
public record ReplayEventsResponse(
        @Schema(description = "Target session identifier")
        String sessionId,

        @Schema(description = "Ordered durable session event records (dynamic DSH event envelope)")
        List<Map<String, Object>> events
) {
}
