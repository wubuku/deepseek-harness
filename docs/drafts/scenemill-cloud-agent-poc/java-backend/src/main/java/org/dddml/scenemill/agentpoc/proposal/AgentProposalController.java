package org.dddml.scenemill.agentpoc.proposal;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.dddml.scenemill.agentpoc.dto.ConfirmProposalRequest;
import org.dddml.scenemill.agentpoc.dto.ConfirmProposalResponse;
import org.dddml.scenemill.agentpoc.dto.ErrorResponse;
import org.dddml.scenemill.agentpoc.tenant.ScenemillPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * User-facing controller for explicit Tier 2 proposal confirmation.
 */
@RestController
@RequestMapping("/api/agent/proposals")
public class AgentProposalController {

    private final AgentProposalService proposalService;

    public AgentProposalController(AgentProposalService proposalService) {
        this.proposalService = proposalService;
    }

    @Operation(summary = "Confirm and execute a persisted Tier 2 action proposal (at most once via CAS)")
    @ApiResponse(responseCode = "200", description = "Proposal executed or transitioned to terminal FAILED")
    @ApiResponse(responseCode = "404", description = "Proposal not found or project unauthorized")
    @ApiResponse(responseCode = "409", description = "Proposal already processed or authoritative price increased")
    @PostMapping("/{proposalId}/confirm")
    public ResponseEntity<ConfirmProposalResponse> confirm(
            @AuthenticationPrincipal ScenemillPrincipal principal,
            @PathVariable String proposalId,
            @RequestBody(required = false) ConfirmProposalRequest request
    ) {
        var displayed = request == null ? null : request.displayedEstimatedCredits();
        return ResponseEntity.ok(proposalService.confirmProposal(principal, proposalId, displayed));
    }

    @ExceptionHandler(AgentProposalService.ProposalNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleNotFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse("NOT_FOUND", "Proposal not found"));
    }

    @ExceptionHandler(AgentProposalService.PriceIncreasedException.class)
    public ResponseEntity<ErrorResponse> handlePriceIncreased(AgentProposalService.PriceIncreasedException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("PRICE_INCREASED", ex.getMessage()));
    }

    @ExceptionHandler(AgentProposalService.ProposalAlreadyProcessedException.class)
    public ResponseEntity<ConfirmProposalResponse> handleAlreadyProcessed(
            AgentProposalService.ProposalAlreadyProcessedException ex
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ConfirmProposalResponse(
                        ex.proposalId(),
                        "ALREADY_PROCESSED",
                        ex.targetTaskId(),
                        ex.authoritativeCredits(),
                        "PROPOSAL_ALREADY_PROCESSED"
                ));
    }
}
