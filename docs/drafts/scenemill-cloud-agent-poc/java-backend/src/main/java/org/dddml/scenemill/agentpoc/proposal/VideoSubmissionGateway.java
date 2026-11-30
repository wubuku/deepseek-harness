package org.dddml.scenemill.agentpoc.proposal;

import java.math.BigDecimal;
import java.util.Map;

/**
 * SPI boundary for downstream costly media generation submission.
 *
 * In SceneMill production (`seedance-research`), this SPI delegates directly to
 * `DirectVideoSubmissionProcessor` under the "一次用户确认最多一次 Provider create" redline.
 */
public interface VideoSubmissionGateway {

    SubmissionResult submit(SubmissionCommand command);

    record SubmissionCommand(
            String proposalId,
            String tenantId,
            String projectId,
            String userId,
            String actionType,
            Map<String, Object> payload,
            BigDecimal authoritativeCredits
    ) {}

    record SubmissionResult(boolean accepted, String targetTaskId, String errorCode) {}
}
