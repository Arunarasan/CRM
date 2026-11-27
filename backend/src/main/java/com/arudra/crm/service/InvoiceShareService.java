package com.arudra.crm.service;

import com.arudra.crm.entity.*;
import com.arudra.crm.repository.InvoiceItemRepository;
import com.arudra.crm.repository.InvoiceRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * The customer's invoice link (/invoice/{token}): a no-login, read-only view of one issued invoice —
 * number, items, totals, paid and balance — that the customer can print or save as PDF.
 * The token is the only credential, is made on first share and reused; staff can turn it off or
 * replace it (the old link then stops working). Each send is logged on the unified timeline.
 */
@Service
public class InvoiceShareService {

    private static final Set<String> NOT_SHAREABLE = Set.of("DRAFT", "CANCELLED");
    private static final Map<String, String> CHANNELS = Map.of(
            "COPY", "copied", "WHATSAPP", "shared on WhatsApp", "SMS", "shared by SMS",
            "EMAIL", "shared by email", "NATIVE", "shared from the device");

    private final InvoiceRepository invoiceRepository;
    private final InvoiceItemRepository invoiceItemRepository;
    private final TimelineService timelineService;

    public InvoiceShareService(InvoiceRepository invoiceRepository, InvoiceItemRepository invoiceItemRepository,
                               TimelineService timelineService) {
        this.invoiceRepository = invoiceRepository;
        this.invoiceItemRepository = invoiceItemRepository;
        this.timelineService = timelineService;
    }

    // ---------------- Staff (authenticated) ----------------

    /** Make sure the invoice has a working link (made once, then reused). */
    @Transactional
    public Map<String, Object> share(Long invoiceId) {
        Invoice inv = find(invoiceId);
        if (NOT_SHAREABLE.contains(String.valueOf(inv.getStatus()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Issue the invoice before sharing it.");
        }
        if (blank(inv.getShareToken())) inv.setShareToken(newToken());
        inv.setShareEnabled(true);
        inv.setSharedAt(LocalDateTime.now());
        return linkState(invoiceRepository.save(inv));
    }

    /** A new token: the old link stops working. */
    @Transactional
    public Map<String, Object> regenerate(Long invoiceId) {
        Invoice inv = find(invoiceId);
        inv.setShareToken(newToken());
        inv.setShareEnabled(true);
        return linkState(invoiceRepository.save(inv));
    }

    @Transactional
    public Map<String, Object> setEnabled(Long invoiceId, boolean enabled) {
        Invoice inv = find(invoiceId);
        if (enabled && blank(inv.getShareToken())) inv.setShareToken(newToken());
        inv.setShareEnabled(enabled);
        return linkState(invoiceRepository.save(inv));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> state(Long invoiceId) {
        return linkState(find(invoiceId));
    }

    /** "Invoice INV-… shared on WhatsApp" on the lead/project timeline; unknown channels are refused. */
    public void logShare(Long invoiceId, String channel) {
        String ch = channel == null ? "" : channel.trim().toUpperCase();
        String verb = CHANNELS.get(ch);
        if (verb == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown share channel.");
        Invoice inv = find(invoiceId);
        String number = inv.getInvoiceNumber() != null ? inv.getInvoiceNumber() : "#" + inv.getId();
        Long projectId = inv.getProject() != null ? inv.getProject().getId() : null;
        Long leadId = inv.getQuotation() != null && inv.getQuotation().getLead() != null
                ? inv.getQuotation().getLead().getId() : null;
        timelineService.record(TimelineService.Entry.of("BILLING", "INVOICE_SHARED",
                        "Invoice " + number + ("COPY".equals(ch) ? " link " : " ") + verb)
                .lead(leadId).project(projectId).ref(inv.getInvoiceNumber()).amount(inv.getTotalAmount()));
    }

    private Invoice find(Long id) {
        return invoiceRepository.findById(id)
                .filter(i -> !Boolean.TRUE.equals(i.getIsDeleted()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found."));
    }

    private static Map<String, Object> linkState(Invoice i) {
        return map("shareToken", i.getShareToken(), "shareEnabled", !Boolean.FALSE.equals(i.getShareEnabled()),
                "sharedAt", i.getSharedAt());
    }

    private static String newToken() {
        // 2 UUIDs = 256 random bits; unguessable and URL-safe.
        return (UUID.randomUUID().toString() + UUID.randomUUID().toString()).replace("-", "");
    }

    // ---------------- Public (token only) ----------------

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "This invoice link is not valid or has been turned off.");
    }

    /** The customer's view: what is on the printed invoice, nothing internal. */
    @Transactional(readOnly = true)
    public Map<String, Object> view(String token) {
        if (token == null || token.length() < 20) throw notFound();
        Invoice inv = invoiceRepository.findByShareToken(token)
                .filter(i -> !Boolean.TRUE.equals(i.getIsDeleted()) && !Boolean.FALSE.equals(i.getShareEnabled())
                        && !NOT_SHAREABLE.contains(String.valueOf(i.getStatus())))
                .orElseThrow(InvoiceShareService::notFound);

        List<Map<String, Object>> items = new ArrayList<>();
        for (InvoiceItem it : invoiceItemRepository.findByInvoiceId(inv.getId())) {
            items.add(map("description", it.getDescription(), "hsnCode", it.getHsnCode(), "unit", it.getUnit(),
                    "quantity", it.getQuantity(), "unitPrice", it.getUnitPrice(), "gstRate", it.getGstRate(),
                    "amount", it.getTotalPrice(), "notes", it.getNotes(), "imageUrl", it.getImageUrl()));
        }

        BillTo b = inv.getBillTo();
        Customer c = inv.getCustomer();
        String name = b != null && !blank(b.getName()) ? b.getName() : c != null ? c.getName() : null;

        return map(
                "invoiceNumber", inv.getInvoiceNumber(),
                "invoiceType", inv.getInvoiceType(),
                "status", inv.getStatus(),
                "date", inv.getDate(),
                "dueDate", inv.getDueDate(),
                "customerName", name,
                "customerAddress", b != null ? b.getAddress() : null,
                "customerGstin", b != null ? b.getGstin() : null,
                "placeOfSupply", inv.getPlaceOfSupply(),
                "quotationNumber", inv.getQuotation() != null ? inv.getQuotation().getQuotationNumber() : null,
                "items", items,
                "subTotal", nz(inv.getSubTotal()),
                "discountAmount", nz(inv.getDiscountAmount()),
                "taxInclusive", Boolean.TRUE.equals(inv.getTaxInclusive()),
                "gstType", inv.getGstType(),
                "gstAmount", nz(inv.getGstAmount()),
                "cgstAmount", nz(inv.getCgstAmount()),
                "sgstAmount", nz(inv.getSgstAmount()),
                "igstAmount", nz(inv.getIgstAmount()),
                "roundOff", nz(inv.getRoundOff()),
                "retentionAmount", nz(inv.getRetentionAmount()),
                "totalAmount", nz(inv.getTotalAmount()),
                "amountPaid", nz(inv.getAmountPaid()),
                "balanceDue", nz(inv.getBalanceDue()),
                "terms", inv.getTerms(),
                "pdfUrl", inv.getSharePdfUrl());
    }

    // ---------------- helpers ----------------

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
    private static boolean blank(String s) { return s == null || s.isBlank(); }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }
}
