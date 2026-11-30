package org.dddml.scenemill.agentpoc.proposal;

import org.dddml.scenemill.agentpoc.auth.DelegatedTokenService;
import org.dddml.scenemill.agentpoc.dto.ErrorResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Internal proposal persistence endpoint called by DSH Worker's `tool-bridge.mjs`.
 *
 * Orthogonal dual-auth design (zero SecurityContextHolder overwrite):
 * - Spring Security `InternalAuthFilter` enforces `ROLE_INTERNAL_WORKER` via `X-Internal-Worker-Secret`
 * - Controller explicitly verifies `X-Delegated-Token` via `DelegatedTokenService` to extract
 *   authoritative `(tenantId, userId, projectId, sessionId)` without trusting tool args.
 */
@RestController
@RequestMapping("/internal/v1/persistence/proposals")
public class InternalProposalController {

    private final DelegatedTokenService delegatedTokenService;
    private final AgentProposalService proposalService;

    public InternalProposalController(
            DelegatedTokenService delegatedTokenService,
            AgentProposalService proposalService
    ) {
        this.delegatedTokenService = delegatedTokenService;
        this.proposalService = proposalService;
    }

    @PostMapping
    public ResponseEntity<?> create(
            @RequestHeader(value = "X-Delegated-Token", required = false) String delegatedToken,
            @RequestBody CreateProposalRequest request
    ) {
        if (delegatedToken == null || delegatedToken.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new ErrorResponse("UNAUTHORIZED", "Missing X-Delegated-Token"));
        }
        DelegatedTokenService.DelegatedClaims claims;
        try {
            claims = delegatedTokenService.verify(delegatedToken.trim());
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new ErrorResponse("UNAUTHORIZED", "Invalid delegated token"));
        }

        String actionType = (request.actionType() == null || request.actionType().isBlank())
                ? "video_submit"
                : request.actionType();
        var created = proposalService.createProposal(
                claims,
                actionType,
                request.payload() == null ? Map.of() : request.payload()
        );
        return ResponseEntity.ok(created);
    }

    public record CreateProposalRequest(String actionType, Map<String, Object> payload) {}
}
