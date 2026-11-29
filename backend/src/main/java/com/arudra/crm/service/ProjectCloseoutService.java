package com.arudra.crm.service;

import com.arudra.crm.entity.*;
import com.arudra.crm.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * "Mark Completed" close-out in one step: the team confirms the work is done (open execution / installation
 * steps are finished), the pending money is collected now, and whatever is left is either kept as pending
 * ("collect later" — the project shows as completed but not fully paid) or given as a discount (a settlement:
 * credit notes on open invoices + agreed reduction). Then the project is completed and handed over.
 * All of it runs in one transaction — any failure leaves the project exactly as it was.
 */
@Service
public class ProjectCloseoutService {

    public static final String LATER = "LATER";
    public static final String DISCOUNT = "DISCOUNT";

    /** Conditions the close-out itself takes care of, so they never block it. */
    private static final Set<String> WORK_CODE = Set.of("Required work completed");
    private static final Set<String> BILLING_CODE = Set.of("Billing conditions satisfied");

    @Autowired private ProjectService projectService;
    @Autowired private ProjectWorkService projectWorkService;
    @Autowired private ProjectCompletionService projectCompletionService;
    @Autowired private ProjectSettlementService settlementService;
    @Autowired private FinanceService financeService;
    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private CustomerPaymentRepository customerPaymentRepository;
    @Autowired private ProjectRoomItemRepository roomItemRepository;

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }

    /** What the Complete dialog shows: work %, money position and what this user may do. */
    @Transactional(readOnly = true)
    public Map<String, Object> preview(Long projectId) {
        Project p = projectService.getProjectById(projectId);
        Map<String, Object> out = new LinkedHashMap<>();
        boolean lines = projectWorkService.hasWorkLines(projectId);
        out.put("hasWorkLines", lines);
        if (lines) {
            out.put("executionPercent", projectWorkService.executionPercent(projectId));
            out.put("installationPercent", projectWorkService.installationPercent(projectId));
            out.put("hasInstallation", hasActiveInstallation(projectId));
        } else {
            List<ProjectRoomItem> items = roomItemRepository.findByRoomPhaseProjectId(projectId).stream()
                    .filter(i -> !"CANCELLED".equalsIgnoreCase(String.valueOf(i.getStatus()))).toList();
            int pct = items.isEmpty() ? (p.getProgress() == null ? 0 : p.getProgress())
                    : (int) Math.round(items.stream().mapToInt(i -> i.getProgress() == null ? 0 : i.getProgress()).average().orElse(0));
            out.put("executionPercent", pct);
            out.put("installationPercent", null);
            out.put("hasInstallation", false);
        }

        BigDecimal value = p.getQuotation() != null && nz(p.getQuotation().getGrandTotal()).signum() > 0
                ? p.getQuotation().getGrandTotal() : nz(p.getBudget());
        out.put("contractValue", value);
        out.put("agreedReduction", nz(p.getAgreedReduction()));
        out.put("paid", nz(customerPaymentRepository.sumConfirmedForProject(projectId)));
        out.put("awaitingApproval", customerPaymentRepository.findByProjectIdAndIsDeletedFalseOrderByPaymentDateDesc(projectId).stream()
                .filter(cp -> "PENDING_APPROVAL".equals(cp.getStatus()))
                .map(cp -> nz(cp.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add));
        out.put("pending", projectService.pendingOf(projectId));
        out.put("paymentConfirmedDirectly", canConfirmPayments());
        out.put("canDiscount", isAdmin());
        return out;
    }

    public static class Request {
        public boolean executionDone;
        public boolean installationDone;
        public boolean clientApproved;
        public boolean productsDelivered;
        public String notes;
        public List<String> photoUrls;
        public boolean force;
        public BigDecimal collectAmount;
        public String paymentMethod;
        public String paymentReference;
        /** LATER (keep as pending) or DISCOUNT (settle the balance). */
        public String balanceAction;
        public String discountReasonCode;
        public String discountReason;
    }

    @Transactional
    public Map<String, Object> complete(Long projectId, Request req, User user) {
        if (!req.clientApproved) throw new IllegalArgumentException("Confirm the client has approved the work.");
        if (!req.productsDelivered) throw new IllegalArgumentException("Confirm all products have been delivered.");
        Project project = projectService.getProjectById(projectId);
        if ("COMPLETED".equalsIgnoreCase(project.getStatus()) || "CLOSED".equalsIgnoreCase(project.getStatus())) {
            throw new IllegalStateException("Project is already completed.");
        }
        if ("CANCELLED".equalsIgnoreCase(project.getStatus())) {
            throw new IllegalStateException("A cancelled project can't be completed.");
        }

        BigDecimal pending = projectService.pendingOf(projectId);
        BigDecimal collect = nz(req.collectAmount).setScale(2, RoundingMode.HALF_UP);
        if (collect.signum() < 0) throw new IllegalArgumentException("Collected amount can't be negative.");
        if (collect.compareTo(pending) > 0) {
            throw new IllegalArgumentException("Collected amount (₹" + collect.toPlainString() + ") is more than the pending amount (₹"
                    + pending.toPlainString() + ").");
        }
        if (collect.signum() > 0 && (req.paymentMethod == null || req.paymentMethod.isBlank())) {
            throw new IllegalArgumentException("Pick how the payment was received.");
        }
        BigDecimal balance = pending.subtract(collect);
        String action = req.balanceAction == null ? LATER : req.balanceAction.trim().toUpperCase();
        boolean discount = DISCOUNT.equals(action) && balance.signum() > 0;
        if (discount && !isAdmin()) throw new IllegalArgumentException("Only an admin can give the balance as a discount.");

        // Readiness gate — minus what this close-out settles itself (ticked work; billing either way, since
        // the balance is now collected, deliberately left for later, or discounted).
        if (!req.force) {
            Object unmet = projectCompletionService.evaluate(projectId).get("unmet");
            List<String> blocking = new ArrayList<>();
            if (unmet instanceof List<?> list) {
                for (Object o : list) {
                    String label = String.valueOf(o);
                    if (BILLING_CODE.contains(label)) continue;
                    if (WORK_CODE.contains(label) && (req.executionDone || req.installationDone)) continue;
                    blocking.add(label);
                }
            }
            if (!blocking.isEmpty()) {
                throw new IllegalStateException("Project isn't ready to complete — " + String.join("; ", blocking)
                        + ". Resolve these or override to force completion.");
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();

        // 1. Work: finish everything still open.
        if (req.executionDone || req.installationDone) {
            if (projectWorkService.hasWorkLines(projectId)) {
                out.putAll(projectWorkService.completeAllWork(projectId, req.executionDone, req.installationDone, user));
            } else if (req.executionDone) {
                out.put("workItemsCompleted", projectService.completeAllRoomItems(projectId));
            }
        }

        // 2. Money collected now.
        if (collect.signum() > 0) {
            List<CustomerPayment> payments = collectPayment(project, collect, req.paymentMethod.trim().toUpperCase(),
                    req.paymentReference, user);
            out.put("paymentsRecorded", payments.size());
            out.put("paymentStatus", payments.isEmpty() ? null : payments.get(0).getStatus());
        }
        out.put("collected", collect);

        // 3. The balance: discount it now, or leave it pending.
        if (discount) {
            BigDecimal cut = balance.min(projectService.pendingOf(projectId));
            if (cut.signum() > 0) {
                settlementService.settle(projectId, cut, req.discountReasonCode, req.discountReason, false, false, user);
            }
            out.put("discount", cut);
        } else if (balance.signum() > 0) {
            out.put("collectLater", balance);
        }

        // 4. Complete + hand over (gate already checked above).
        projectService.completeWithHandover(projectId, true, true, req.notes, req.photoUrls, true, user);
        out.put("pendingAfter", projectService.pendingOf(projectId));
        return out;
    }

    /**
     * Records the money against open invoices oldest-first (so their balances really fall); anything beyond
     * them is kept on account against the project. Admin / finance payments are confirmed at once; anyone
     * else's wait for approval like a field collection.
     */
    private List<CustomerPayment> collectPayment(Project project, BigDecimal amount, String method, String reference, User user) {
        if (project.getCustomer() == null) throw new IllegalStateException("This project has no customer to record a payment for.");
        String status = canConfirmPayments() ? "CONFIRMED" : "PENDING_APPROVAL";
        List<CustomerPayment> recorded = new ArrayList<>();
        BigDecimal left = amount;
        if ("CONFIRMED".equals(status)) {
            List<Invoice> open = invoiceRepository.findByProjectIdIn(List.of(project.getId())).stream()
                    .filter(i -> !Boolean.TRUE.equals(i.getIsDeleted()))
                    .filter(i -> !List.of("PAID", "CANCELLED", "DRAFT").contains(String.valueOf(i.getStatus()).toUpperCase()))
                    .sorted(Comparator.comparing(Invoice::getId))
                    .toList();
            for (Invoice inv : open) {
                if (left.signum() <= 0) break;
                BigDecimal bal = inv.getBalanceDue() != null ? inv.getBalanceDue()
                        : nz(inv.getTotalAmount()).subtract(nz(inv.getAmountPaid()));
                if (bal.signum() <= 0) continue;
                BigDecimal part = bal.min(left);
                recorded.add(financeService.recordPayment(payment(project, inv, part, method, reference, status), user));
                left = left.subtract(part);
            }
        }
        if (left.signum() > 0) {
            recorded.add(financeService.recordPayment(payment(project, null, left, method, reference, status), user));
        }
        return recorded;
    }

    private static CustomerPayment payment(Project project, Invoice invoice, BigDecimal amount, String method,
                                           String reference, String status) {
        CustomerPayment cp = new CustomerPayment();
        cp.setCustomer(project.getCustomer());
        cp.setProject(project);
        cp.setInvoice(invoice);
        cp.setAmount(amount);
        cp.setPaymentMethod(method);
        cp.setReferenceNumber(reference == null || reference.isBlank() ? null : reference.trim());
        cp.setPaymentStage("FINAL_SETTLEMENT");
        cp.setPaymentType("FULL");
        cp.setStatus(status);
        cp.setRemarks("Collected at project completion");
        return cp;
    }

    private boolean hasActiveInstallation(Long projectId) {
        return projectWorkService.hasActiveInstallation(projectId);
    }

    private static Set<String> authorities() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return Set.of();
        Set<String> out = new HashSet<>();
        for (GrantedAuthority a : auth.getAuthorities()) out.add(a.getAuthority());
        return out;
    }

    private static boolean isAdmin() {
        return authorities().contains("ROLE_ADMIN");
    }

    private static boolean canConfirmPayments() {
        Set<String> a = authorities();
        return a.contains("ROLE_ADMIN") || a.contains("FINANCE_WRITE");
    }
}
