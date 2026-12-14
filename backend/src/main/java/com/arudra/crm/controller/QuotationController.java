package com.arudra.crm.controller;

import com.arudra.crm.entity.Project;
import com.arudra.crm.entity.ProjectPayment;
import com.arudra.crm.entity.Quotation;
import com.arudra.crm.security.CurrentUserService;
import com.arudra.crm.service.ProjectService;
import com.arudra.crm.service.QuotationService;
import com.arudra.crm.service.QuotationShareService;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/quotations")
public class QuotationController {

    private static final String READ = "hasAuthority('ROLE_ADMIN') or hasAuthority('QUOTATION_READ')";
    private static final String WRITE = "hasAuthority('ROLE_ADMIN') or hasAuthority('QUOTATION_WRITE')";
    private static final String DELETE = "hasAuthority('ROLE_ADMIN') or hasAuthority('QUOTATION_DELETE')";
    private static final String APPROVE = "hasAuthority('ROLE_ADMIN') or hasAuthority('QUOTATION_APPROVE')";

    private final QuotationService quotationService;
    private final CurrentUserService currentUserService;
    private final ProjectService projectService;
    private final QuotationShareService shareService;

    public QuotationController(QuotationService quotationService, CurrentUserService currentUserService,
                              ProjectService projectService, QuotationShareService shareService) {
        this.quotationService = quotationService;
        this.currentUserService = currentUserService;
        this.projectService = projectService;
        this.shareService = shareService;
    }

    // ---- Customer link (/q/{token}) sent by "Share Quote" ----

    @GetMapping("/{id}/share")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> shareState(@PathVariable Long id) {
        return ResponseEntity.ok(shareService.state(id));
    }

    /** Make (or keep) the quotation's customer link, remembering the PDF sent with it. */
    @PostMapping("/{id}/share")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> share(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body) {
        Object pdf = body == null ? null : body.get("pdfUrl");
        Map<String, Object> res = new java.util.LinkedHashMap<>(shareService.share(id, pdf == null ? null : pdf.toString()));
        // The signature line of the message that goes with the link.
        var me = currentUserService.getCurrentUser();
        res.put("staffName", me != null ? me.getName() : null);
        return ResponseEntity.ok(res);
    }

    /** Log one send of the customer link (copy / WhatsApp / SMS / email / device share) on the timeline. */
    @PostMapping("/{id}/share/log")
    @PreAuthorize(READ)
    public ResponseEntity<Void> logShare(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Object ch = body == null ? null : body.get("channel");
        Object inv = body == null ? null : body.get("invoiceId");
        Long invoiceId = inv instanceof Number n ? n.longValue() : null;
        shareService.logShare(id, ch == null ? null : ch.toString(), invoiceId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/share/regenerate")
    @PreAuthorize(WRITE)
    public ResponseEntity<Map<String, Object>> regenerateShare(@PathVariable Long id) {
        return ResponseEntity.ok(shareService.regenerate(id));
    }

    @PutMapping("/{id}/share")
    @PreAuthorize(WRITE)
    public ResponseEntity<Map<String, Object>> setShareEnabled(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return ResponseEntity.ok(shareService.setEnabled(id, Boolean.TRUE.equals(body.get("enabled"))));
    }

    @GetMapping
    @PreAuthorize(READ)
    public ResponseEntity<Page<Quotation>> getAllQuotations(
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(quotationService.getQuotations(search, page, size));
    }

    @GetMapping("/{id}")
    @PreAuthorize(READ)
    public ResponseEntity<Quotation> getQuotationById(@PathVariable Long id) {
        return ResponseEntity.ok(quotationService.getQuotationForView(id));
    }

    @GetMapping("/{id}/revisions")
    @PreAuthorize(READ)
    public ResponseEntity<List<Quotation>> getRevisionFamily(@PathVariable Long id) {
        return ResponseEntity.ok(quotationService.getRevisionFamily(id));
    }

    @PostMapping
    @PreAuthorize(WRITE)
    public ResponseEntity<Quotation> createQuotation(@RequestBody Quotation quotation) {
        return ResponseEntity.ok(quotationService.createQuotation(quotation, currentUserService.getCurrentUser()));
    }

    @PutMapping("/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Quotation> updateQuotation(@PathVariable Long id, @RequestBody Quotation quotation) {
        return ResponseEntity.ok(quotationService.updateQuotation(id, quotation, currentUserService.getCurrentUser()));
    }

    @PostMapping("/{id}/sync-from-boq")
    @PreAuthorize(WRITE)
    public ResponseEntity<Quotation> syncFromBoq(@PathVariable Long id) {
        return ResponseEntity.ok(quotationService.syncFromBoq(id, currentUserService.getCurrentUser()));
    }

    @PostMapping("/{id}/duplicate")
    @PreAuthorize(WRITE)
    public ResponseEntity<Quotation> duplicateQuotation(@PathVariable Long id) {
        return ResponseEntity.ok(quotationService.duplicateQuotation(id, currentUserService.getCurrentUser()));
    }

    @PostMapping("/{id}/revise")
    @PreAuthorize(WRITE)
    public ResponseEntity<Quotation> createRevision(@PathVariable Long id) {
        return ResponseEntity.ok(quotationService.createRevision(id, currentUserService.getCurrentUser()));
    }

    @PutMapping("/{id}/approval")
    @PreAuthorize(APPROVE)
    public ResponseEntity<Quotation> updateApprovalStatus(@PathVariable Long id, @RequestParam String status) {
        return ResponseEntity.ok(quotationService.updateApprovalStatus(id, status, currentUserService.getCurrentUser()));
    }

    /** Customer approves a subset of quotation items — drives partial execution. */
    @PostMapping("/{id}/approve-items")
    @PreAuthorize(APPROVE)
    public ResponseEntity<Quotation> approveItems(@PathVariable Long id, @RequestBody Map<String, Object> payload) {
        List<Long> itemIds = extractIds(payload);
        return ResponseEntity.ok(quotationService.approveItems(id, itemIds, currentUserService.getCurrentUser()));
    }

    /** Customer final scope: listed items approved, all others dropped, quotation approved. */
    @PostMapping("/{id}/customer-approval")
    @PreAuthorize(APPROVE)
    public ResponseEntity<Quotation> customerApprove(@PathVariable Long id, @RequestBody Map<String, Object> payload) {
        return ResponseEntity.ok(quotationService.customerApprove(id, extractIds(payload), currentUserService.getCurrentUser()));
    }

    @PostMapping("/{id}/reject-items")
    @PreAuthorize(APPROVE)
    public ResponseEntity<Quotation> rejectItems(@PathVariable Long id, @RequestBody Map<String, Object> payload) {
        List<Long> itemIds = extractIds(payload);
        return ResponseEntity.ok(quotationService.rejectItems(id, itemIds, currentUserService.getCurrentUser()));
    }

    @PostMapping("/{id}/reserve-inventory")
    @PreAuthorize(WRITE)
    public ResponseEntity<Void> reserveInventory(@PathVariable Long id) {
        quotationService.reserveInventory(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/release-inventory")
    @PreAuthorize(WRITE)
    public ResponseEntity<Void> releaseInventory(@PathVariable Long id) {
        quotationService.releaseInventory(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/convert-to-project")
    @PreAuthorize("hasAuthority('ROLE_ADMIN') or @leadAccessService.can('CONVERT')")
    public ResponseEntity<List<Project>> convertToProject(@PathVariable Long id,
            @RequestParam(required = false) String splitBy,
            @RequestBody(required = false) Map<String, Object> body) {
        // Optional advance payment captured at conversion — recorded against the first project.
        BigDecimal advance = null;
        String method = null;
        if (body != null) {
            Object raw = body.get("advanceAmount");
            if (raw != null && !String.valueOf(raw).isBlank()) {
                try { advance = new BigDecimal(String.valueOf(raw).replace(",", "")); } catch (NumberFormatException ignored) { }
            }
            method = body.get("advancePaymentMethod") != null ? String.valueOf(body.get("advancePaymentMethod")) : null;
        }
        List<Project> projects = quotationService.convertToProjectWithAdvance(
                id, splitBy, currentUserService.getCurrentUser(), advance, method);
        return ResponseEntity.ok(projects);
    }

    @PutMapping("/{id}/sign")
    @PreAuthorize(WRITE)
    public ResponseEntity<Quotation> saveSignature(@PathVariable Long id, @RequestBody Map<String, String> payload) {
        return ResponseEntity.ok(quotationService.saveSignature(id, payload.get("signature"), currentUserService.getCurrentUser()));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(DELETE)
    public ResponseEntity<Void> deleteQuotation(@PathVariable Long id) {
        quotationService.deleteQuotation(id);
        return ResponseEntity.ok().build();
    }

    @SuppressWarnings("unchecked")
    private List<Long> extractIds(Map<String, Object> payload) {
        List<Object> raw = (List<Object>) payload.get("itemIds");
        return raw.stream().map(o -> Long.valueOf(o.toString())).toList();
    }
}
