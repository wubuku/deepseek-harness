package org.dddml.scenemill.agentpoc.tenant;

import java.util.Set;

/**
 * Immutable request-scoped principal modeled after SceneMill's ScenemillPrincipal.
 * Never exposes JPA User entities across service or controller boundaries.
 */
public record ScenemillPrincipal(
        String userId,
        String tenantId,
        String role,
        Set<String> grantedProjectIds
) {
    public boolean canAccessProject(String projectId) {
        if ("ADMIN".equals(role) || "PRODUCER".equals(role)) {
            return true;
        }
        return grantedProjectIds != null && grantedProjectIds.contains(projectId);
    }
}
