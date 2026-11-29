package com.arudra.crm.controller;

import com.arudra.crm.entity.Boq;
import com.arudra.crm.entity.Quotation;
import com.arudra.crm.security.CurrentUserService;
import com.arudra.crm.service.ProjectQuoteChangeService;
import com.arudra.crm.service.QuoteWorkspaceService;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** The lead's combined Measurement & Quotation workspace — see {@link QuoteWorkspaceService}. */
@RestController
@RequestMapping("/api/quote-workspace")
public class QuoteWorkspaceController {

    // Pricing access is what the workspace is about; skipping the in-between approvals is deliberate.
    private static final String WRITE = "hasAuthority('ROLE_ADMIN') or hasAuthority('BOQ_WRITE')";

    // Reading contract values / quote status: pricing or project read access (AUD-003).
    private static final String READ = "hasAuthority('ROLE_ADMIN') or hasAuthority('BOQ_READ') "
            + "or hasAuthority('BOQ_WRITE') or hasAuthority('PROJECT_READ')";

    // Changing a running project's quote: admins and project managers only.
    private static final String PROJECT_CHANGE = "hasAuthority('ROLE_ADMIN')";

    private final QuoteWorkspaceService service;
    private final ProjectQuoteChangeService projectChanges;
    private final CurrentUserService currentUserService;

    public QuoteWorkspaceController(QuoteWorkspaceService service, ProjectQuoteChangeService projectChanges,
                                    CurrentUserService currentUserService) {
        this.service = service;
        this.projectChanges = projectChanges;
        this.currentUserService = currentUserService;
    }

    /** The project's quote: current quotation, contract value, whether a change is open / allowed. */
    @GetMapping("/project/{projectId}")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> projectStatus(@PathVariable Long projectId) {
        return ResponseEntity.ok(projectChanges.status(projectId));
    }

    /** Unlocks the project's own price sheet for a customer change (no new project, ever). */
    @PostMapping("/project/{projectId}/change")
    @PreAuthorize(PROJECT_CHANGE)
    public ResponseEntity<Map<String, Object>> startProjectChange(@PathVariable Long projectId) {
        return ResponseEntity.ok(projectChanges.startChange(projectId, currentUserService.getCurrentUser()));
    }

    /** Closes an open change that has no edits (the sheet still matches the project's quote). */
    @PostMapping("/project/{projectId}/discard-change")
    @PreAuthorize(PROJECT_CHANGE)
    public ResponseEntity<Map<String, Object>> discardProjectChange(@PathVariable Long projectId) {
        return ResponseEntity.ok(projectChanges.discardChange(projectId, currentUserService.getCurrentUser()));
    }

    /**
     * A completed project needs work that wasn't in its quote: reopen it (back to Running, work tasks
     * reopened, sheet unlocked for the extra works). Body: {reason}.
     */
    @PostMapping("/project/{projectId}/reopen")
    @PreAuthorize(PROJECT_CHANGE)
    public ResponseEntity<Map<String, Object>> reopenProject(@PathVariable Long projectId,
                                                             @RequestBody(required = false) Map<String, String> body) {
        return ResponseEntity.ok(projectChanges.reopenForRework(projectId, body == null ? null : body.get("reason"),
                currentUserService.getCurrentUser()));
    }

    /** Customer approved the change → the same project is updated to the new quote. */
    @PostMapping("/project/{projectId}/approve-change")
    @PreAuthorize(PROJECT_CHANGE)
    public ResponseEntity<Map<String, Object>> approveProjectChange(@PathVariable Long projectId) {
        return ResponseEntity.ok(projectChanges.approveChange(projectId, currentUserService.getCurrentUser()));
    }

    /** The lead's existing project this sheet's quote would update ({} when the lead has none). */
    @GetMapping("/boq/{boqId}/lead-project")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> leadProject(@PathVariable Long boqId) {
        return ResponseEntity.ok(projectChanges.leadProject(boqId));
    }

    /** Applies this lead sheet's approved quote to the lead's existing project (same project, new quote no.). */
    @PostMapping("/boq/{boqId}/apply-to-project")
    @PreAuthorize(PROJECT_CHANGE)
    public ResponseEntity<Map<String, Object>> applyToProject(@PathVariable Long boqId) {
        return ResponseEntity.ok(projectChanges.applyLeadSheet(boqId, currentUserService.getCurrentUser()));
    }

    /** Rejects a field employee's pending request to apply this quote to the lead's project. */
    @PostMapping("/boq/{boqId}/reject-project-update")
    @PreAuthorize(PROJECT_CHANGE)
    public ResponseEntity<Map<String, Object>> rejectProjectUpdate(@PathVariable Long boqId,
            @RequestBody(required = false) Map<String, String> body) {
        return ResponseEntity.ok(projectChanges.rejectLeadUpdate(boqId, body != null ? body.get("reason") : null,
                currentUserService.getCurrentUser()));
    }

    /** Opens the pricing sheet for a lead, creating the measurement and BOQ when missing. */
    @PostMapping("/lead/{leadId}/start-pricing")
    @PreAuthorize(WRITE)
    public ResponseEntity<Map<String, Object>> startPricing(@PathVariable Long leadId) {
        try {
            return ResponseEntity.ok(service.startPricing(leadId, currentUserService.getCurrentUser()));
        } catch (CannotAcquireLockException | DataIntegrityViolationException e) {
            // Idempotent (finds-or-creates): a lock conflict, or losing a race with a parallel call that
            // created the measurement/BOQ first (unique-number clash), is safe to retry once — the retry
            // finds what the other call created.
            return ResponseEntity.ok(service.startPricing(leadId, currentUserService.getCurrentUser()));
        }
    }

    /** The sheet's quotation — created on first use, otherwise synced to the sheet. Sheet stays editable. */
    @PostMapping("/boq/{boqId}/live-quote")
    @PreAuthorize(WRITE)
    public ResponseEntity<Quotation> liveQuote(@PathVariable Long boqId) {
        return ResponseEntity.ok(service.liveQuote(boqId, currentUserService.getCurrentUser()));
    }

    /** Customer approved the ticked items on the sheet → quotation approved, sheet locked. */
    @PostMapping("/boq/{boqId}/customer-approval")
    @PreAuthorize("hasAuthority('ROLE_ADMIN') or (hasAuthority('BOQ_WRITE') and hasAuthority('QUOTATION_APPROVE'))")
    public ResponseEntity<Quotation> customerApproval(@PathVariable Long boqId) {
        return ResponseEntity.ok(service.customerApproval(boqId, currentUserService.getCurrentUser()));
    }

    /** Change after approval: approved quotation → REVISED, new editable sheet (next quote = new number). */
    @PostMapping("/boq/{boqId}/reopen")
    @PreAuthorize(WRITE)
    public ResponseEntity<Boq> reopen(@PathVariable Long boqId) {
        return ResponseEntity.ok(service.reopen(boqId, currentUserService.getCurrentUser()));
    }

    /** Finishes the measurement, approves the pricing and raises the full quotation in one step. */
    @PostMapping("/boq/{boqId}/generate-quotation")
    @PreAuthorize(WRITE)
    public ResponseEntity<Quotation> generateQuotation(@PathVariable Long boqId) {
        return ResponseEntity.ok(service.generateQuotation(boqId, currentUserService.getCurrentUser()));
    }
}
