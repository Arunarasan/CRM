package com.arudra.crm.controller;

import com.arudra.crm.entity.*;
import com.arudra.crm.security.CurrentUserService;
import com.arudra.crm.service.FinanceReportService;
import com.arudra.crm.service.FinanceService;
import com.arudra.crm.service.ProjectFinanceService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Enterprise Billing & Finance API. Coexists with the legacy /api/billing endpoints;
 * everything financial going forward should use this surface.
 */
@RestController
@RequestMapping("/api/finance")
public class FinanceController {

    private static final String READ = "hasAuthority('ROLE_ADMIN') or hasAuthority('FINANCE_READ')";
    private static final String WRITE = "hasAuthority('ROLE_ADMIN') or hasAuthority('FINANCE_WRITE')";
    private static final String APPROVE = "hasAuthority('ROLE_ADMIN') or hasAuthority('FINANCE_APPROVE')";
    private static final String COLLECT = "hasAuthority('ROLE_ADMIN') or hasAuthority('FINANCE_WRITE') or hasAuthority('FINANCE_COLLECT')";

    @Autowired private FinanceService financeService;
    @Autowired private ProjectFinanceService projectFinanceService;
    @Autowired private FinanceReportService reportService;
    @Autowired private com.arudra.crm.service.SalesReturnService salesReturnService;
    @Autowired private com.arudra.crm.service.CompanyTransactionService companyTransactionService;
    @Autowired private CurrentUserService currentUserService;
    @Autowired private com.arudra.crm.service.InvoiceShareService invoiceShareService;

    // =====================================================================
    // Invoices
    // =====================================================================

    @GetMapping("/invoices")
    @PreAuthorize(READ)
    public ResponseEntity<Page<Invoice>> searchInvoices(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String invoiceType,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(financeService.searchInvoices(status, invoiceType, customerId, projectId,
                from, to, search, page, size));
    }

    @GetMapping("/invoices/{id}")
    @PreAuthorize(READ)
    public ResponseEntity<Invoice> getInvoice(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.getInvoice(id));
    }

    @GetMapping("/invoices/{id}/items")
    @PreAuthorize(READ)
    public ResponseEntity<List<InvoiceItem>> getInvoiceItems(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.getInvoiceItems(id));
    }

    @GetMapping("/invoices/{id}/payments")
    @PreAuthorize(READ)
    public ResponseEntity<List<CustomerPayment>> getInvoicePayments(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.getPaymentsForInvoice(id));
    }

    public static class InvoiceRequest {
        public Invoice invoice;
        public List<InvoiceItem> items;
    }

    @PostMapping("/invoices")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> createInvoice(@RequestBody InvoiceRequest request) {
        return ResponseEntity.ok(financeService.createInvoice(request.invoice, request.items));
    }

    /** Walk-in / counter sale: project-less product invoice (+ optional installation task). */
    @PostMapping("/counter-sale")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> createCounterSale(@RequestBody @jakarta.validation.Valid com.arudra.crm.dto.CounterSaleRequest request) {
        return ResponseEntity.ok(financeService.createCounterSale(request, currentUserService.getCurrentUser()));
    }

    /** Edit an issued counter-sale bill (lines/prices/GST/discount); stock and ledger are adjusted. */
    @PutMapping("/counter-sale/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> updateCounterSale(@PathVariable Long id, @RequestBody @jakarta.validation.Valid com.arudra.crm.dto.CounterSaleRequest request) {
        return ResponseEntity.ok(financeService.updateCounterSale(id, request, currentUserService.getCurrentUser()));
    }

    /** Employees an installation task can be assigned to. */
    @GetMapping("/assignable-employees")
    @PreAuthorize(READ)
    public ResponseEntity<List<com.arudra.crm.dto.lead.UserSummaryDTO>> assignableEmployees() {
        return ResponseEntity.ok(financeService.getAssignableEmployees());
    }

    @PutMapping("/invoices/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> updateDraftInvoice(@PathVariable Long id, @RequestBody InvoiceRequest request) {
        return ResponseEntity.ok(financeService.updateDraftInvoice(id, request.invoice, request.items));
    }

    /** Terms & notes can be edited on any non-cancelled invoice (they don't change the amounts). */
    @PutMapping("/invoices/{id}/terms")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> updateInvoiceTerms(@PathVariable Long id, @RequestBody java.util.Map<String, String> body) {
        return ResponseEntity.ok(financeService.updateInvoiceTerms(id, body.get("terms"), body.get("notes")));
    }

    @PostMapping("/invoices/{id}/issue")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> issueInvoice(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.issueInvoice(id));
    }

    @PostMapping("/invoices/{id}/send")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> markSent(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.markSent(id));
    }

    @PostMapping("/invoices/{id}/mark-paid")
    @PreAuthorize(COLLECT)
    public ResponseEntity<Invoice> markInvoicePaid(@PathVariable Long id,
                                                   @RequestBody(required = false) List<com.arudra.crm.dto.InvoicePaymentSplit> splits) {
        return ResponseEntity.ok(financeService.markInvoicePaid(id, splits, currentUserService.getCurrentUser()));
    }

    @PostMapping("/invoices/{id}/mark-unpaid")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> markInvoiceUnpaid(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.markInvoiceUnpaid(id));
    }

    @PostMapping("/invoices/{id}/cancel")
    @PreAuthorize(APPROVE)
    public ResponseEntity<Invoice> cancelInvoice(@PathVariable Long id,
                                                 @RequestParam(required = false) String reason) {
        return ResponseEntity.ok(financeService.cancelInvoice(id, reason));
    }

    @GetMapping("/invoices/{id}/delete-impact")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<java.util.Map<String, Object>> deleteImpact(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.deleteImpact(id));
    }

    /** Admin only; remark required. The bill is cancelled and hidden; its payments are removed or unlinked. */
    @DeleteMapping("/invoices/{id}")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<Void> deleteInvoice(@PathVariable Long id, @RequestParam String remark,
                                              @RequestParam(defaultValue = "false") boolean removePayments) {
        financeService.deleteInvoice(id, remark, removePayments, currentUserService.getCurrentUser());
        return ResponseEntity.noContent().build();
    }

    // ---- Customer invoice link (/invoice/{token}) ----

    @GetMapping("/invoices/{id}/share")
    @PreAuthorize(READ)
    public ResponseEntity<java.util.Map<String, Object>> invoiceShareState(@PathVariable Long id) {
        return ResponseEntity.ok(invoiceShareService.state(id));
    }

    /** Make (or keep) the invoice's customer link. */
    @PostMapping("/invoices/{id}/share")
    @PreAuthorize(READ)
    public ResponseEntity<java.util.Map<String, Object>> shareInvoice(@PathVariable Long id) {
        return ResponseEntity.ok(invoiceShareService.share(id));
    }

    @PostMapping("/invoices/{id}/share/regenerate")
    @PreAuthorize(WRITE)
    public ResponseEntity<java.util.Map<String, Object>> regenerateInvoiceShare(@PathVariable Long id) {
        return ResponseEntity.ok(invoiceShareService.regenerate(id));
    }

    @PutMapping("/invoices/{id}/share")
    @PreAuthorize(WRITE)
    public ResponseEntity<java.util.Map<String, Object>> setInvoiceShareEnabled(@PathVariable Long id,
                                                                                @RequestBody java.util.Map<String, Object> body) {
        return ResponseEntity.ok(invoiceShareService.setEnabled(id, Boolean.TRUE.equals(body.get("enabled"))));
    }

    /** Log one send of the invoice link (copy / WhatsApp / SMS / email / device share) on the timeline. */
    @PostMapping("/invoices/{id}/share/log")
    @PreAuthorize(READ)
    public ResponseEntity<Void> logInvoiceShare(@PathVariable Long id, @RequestBody java.util.Map<String, Object> body) {
        Object ch = body == null ? null : body.get("channel");
        invoiceShareService.logShare(id, ch == null ? null : ch.toString());
        return ResponseEntity.noContent().build();
    }

    /** Show / hide the invoice (with its PDF, paid amount and balance) on the customer's quotation link. */
    @PutMapping("/invoices/{id}/quote-share")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> setQuoteShare(@PathVariable Long id, @RequestBody java.util.Map<String, Object> body) {
        Object pdf = body.get("pdfUrl");
        return ResponseEntity.ok(financeService.setQuoteShare(id, Boolean.TRUE.equals(body.get("enabled")),
                pdf == null ? null : pdf.toString()));
    }

    @PostMapping("/invoices/{id}/recalculate")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> recalculate(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.recalculateInvoice(id));
    }

    @PostMapping("/invoices/generate-from-quotation/{quotationId}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> generateFromQuotation(@PathVariable Long quotationId,
                                                         @RequestParam(required = false) BigDecimal advancePercent,
                                                         @RequestParam(defaultValue = "true") boolean draft) {
        return ResponseEntity.ok(financeService.generateFromQuotation(quotationId, advancePercent, draft));
    }

    @PostMapping("/schedules/{scheduleId}/generate-invoice")
    @PreAuthorize(WRITE)
    public ResponseEntity<Invoice> generateStageInvoice(@PathVariable Long scheduleId) {
        return ResponseEntity.ok(financeService.generateStageInvoice(scheduleId));
    }

    // =====================================================================
    // Payments
    // =====================================================================

    @GetMapping("/payments")
    @PreAuthorize(READ)
    public ResponseEntity<Page<CustomerPayment>> searchPayments(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) Long projectId,
            @RequestParam(required = false) String method,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(financeService.searchPayments(status, customerId, projectId, method,
                from, to, search, page, size));
    }

    @GetMapping("/payments/pending-approval")
    @PreAuthorize(READ)
    public ResponseEntity<List<CustomerPayment>> pendingApprovalPayments() {
        return ResponseEntity.ok(financeService.getPendingApprovalPayments());
    }

    @PostMapping("/payments")
    @PreAuthorize(COLLECT)
    public ResponseEntity<CustomerPayment> recordPayment(@RequestBody CustomerPayment payment) {
        return ResponseEntity.ok(financeService.recordPayment(payment, currentUserService.getCurrentUser()));
    }

    @PutMapping("/payments/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<CustomerPayment> updatePayment(@PathVariable Long id, @RequestBody CustomerPayment payment) {
        return ResponseEntity.ok(financeService.updatePayment(id, payment, currentUserService.getCurrentUser()));
    }

    @DeleteMapping("/payments/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Void> deletePayment(@PathVariable Long id, @RequestBody(required = false) java.util.Map<String, String> body) {
        financeService.deletePayment(id, body == null ? null : body.get("reason"), currentUserService.getCurrentUser());
        return ResponseEntity.ok().build();
    }

    @PostMapping("/payments/{id}/approve")
    @PreAuthorize(APPROVE)
    public ResponseEntity<CustomerPayment> approvePayment(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.approvePayment(id));
    }

    @PostMapping("/payments/{id}/reject")
    @PreAuthorize(APPROVE)
    public ResponseEntity<CustomerPayment> rejectPayment(@PathVariable Long id,
                                                         @RequestParam(required = false) String reason) {
        return ResponseEntity.ok(financeService.rejectPayment(id, reason));
    }

    // =====================================================================
    // Credit / Debit notes
    // =====================================================================

    @GetMapping("/notes")
    @PreAuthorize(READ)
    public ResponseEntity<Page<CreditDebitNote>> getNotes(@RequestParam(defaultValue = "0") int page,
                                                          @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(financeService.getNotes(page, size));
    }

    @PostMapping("/notes")
    @PreAuthorize(WRITE)
    public ResponseEntity<CreditDebitNote> addNote(@RequestBody CreditDebitNote note) {
        return ResponseEntity.ok(financeService.addNote(note));
    }

    @PostMapping("/notes/{id}/cancel")
    @PreAuthorize(APPROVE)
    public ResponseEntity<CreditDebitNote> cancelNote(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.cancelNote(id));
    }

    // =====================================================================
    // Sales / product returns
    // =====================================================================

    /** Which lines (and how much) can still be returned from an invoice. */
    @GetMapping("/invoices/{id}/returnable")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> returnableItems(@PathVariable Long id) {
        return ResponseEntity.ok(salesReturnService.getReturnableItems(id));
    }

    @GetMapping("/sales-returns")
    @PreAuthorize(READ)
    public ResponseEntity<Page<SalesReturn>> getSalesReturns(@RequestParam(defaultValue = "0") int page,
                                                             @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(salesReturnService.getReturns(page, size));
    }

    @GetMapping("/sales-returns/{id}")
    @PreAuthorize(READ)
    public ResponseEntity<SalesReturn> getSalesReturn(@PathVariable Long id) {
        return ResponseEntity.ok(salesReturnService.getReturn(id));
    }

    @GetMapping("/sales-returns/{id}/items")
    @PreAuthorize(READ)
    public ResponseEntity<List<SalesReturnItem>> getSalesReturnItems(@PathVariable Long id) {
        return ResponseEntity.ok(salesReturnService.getReturnItems(id));
    }

    @PostMapping("/sales-returns")
    @PreAuthorize(WRITE)
    public ResponseEntity<SalesReturn> createSalesReturn(@RequestBody @jakarta.validation.Valid com.arudra.crm.dto.SalesReturnRequest request) {
        return ResponseEntity.ok(salesReturnService.createReturn(request, currentUserService.getCurrentUser()));
    }

    // =====================================================================
    // Refunds
    // =====================================================================

    @GetMapping("/refunds")
    @PreAuthorize(READ)
    public ResponseEntity<Page<Refund>> getRefunds(@RequestParam(defaultValue = "0") int page,
                                                   @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(financeService.getRefunds(page, size));
    }

    @PostMapping("/refunds")
    @PreAuthorize(WRITE)
    public ResponseEntity<Refund> requestRefund(@RequestBody Refund refund) {
        return ResponseEntity.ok(financeService.requestRefund(refund, currentUserService.getCurrentUser()));
    }

    @PostMapping("/refunds/{id}/approve")
    @PreAuthorize(APPROVE)
    public ResponseEntity<Refund> approveRefund(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.decideRefund(id, true, currentUserService.getCurrentUser()));
    }

    @PostMapping("/refunds/{id}/reject")
    @PreAuthorize(APPROVE)
    public ResponseEntity<Refund> rejectRefund(@PathVariable Long id) {
        return ResponseEntity.ok(financeService.decideRefund(id, false, currentUserService.getCurrentUser()));
    }

    public static class RefundPayoutRequest {
        public String paymentMethod;
        public String referenceNumber;
    }

    @PostMapping("/refunds/{id}/mark-paid")
    @PreAuthorize(APPROVE)
    public ResponseEntity<Refund> markRefundPaid(@PathVariable Long id, @RequestBody RefundPayoutRequest request) {
        return ResponseEntity.ok(financeService.markRefundPaid(id, request.paymentMethod, request.referenceNumber));
    }

    // =====================================================================
    // Payment schedules
    // =====================================================================

    @GetMapping("/projects/{projectId}/schedules")
    @PreAuthorize(READ)
    public ResponseEntity<List<PaymentSchedule>> getSchedules(@PathVariable Long projectId) {
        return ResponseEntity.ok(financeService.getSchedulesForProject(projectId));
    }

    @PostMapping("/schedules")
    @PreAuthorize(WRITE)
    public ResponseEntity<PaymentSchedule> saveSchedule(@RequestBody PaymentSchedule schedule) {
        return ResponseEntity.ok(financeService.saveSchedule(schedule));
    }

    @DeleteMapping("/schedules/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Void> deleteSchedule(@PathVariable Long id) {
        financeService.deleteSchedule(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/projects/{projectId}/schedules/generate-default")
    @PreAuthorize(WRITE)
    public ResponseEntity<List<PaymentSchedule>> generateDefaultSchedule(@PathVariable Long projectId) {
        return ResponseEntity.ok(financeService.generateDefaultSchedule(projectId));
    }

    /** Combined completion tracker: work % + payment %, and each milestone's trigger/status. */
    @GetMapping("/projects/{projectId}/billing-progress")
    @PreAuthorize(READ)
    public ResponseEntity<java.util.Map<String, Object>> getBillingProgress(@PathVariable Long projectId) {
        return ResponseEntity.ok(financeService.getBillingProgress(projectId));
    }

    // =====================================================================
    // Ledger & outstanding
    // =====================================================================

    @GetMapping("/customers/{customerId}/ledger")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> getCustomerLedger(
            @PathVariable Long customerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(financeService.getCustomerLedger(customerId, from, to));
    }

    @GetMapping("/customers/{customerId}/outstanding")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> getCustomerOutstanding(@PathVariable Long customerId) {
        return ResponseEntity.ok(financeService.getCustomerOutstanding(customerId));
    }

    @GetMapping("/outstanding")
    @PreAuthorize(READ)
    public ResponseEntity<List<Map<String, Object>>> getAllOutstanding() {
        return ResponseEntity.ok(financeService.getAllOutstanding());
    }

    // =====================================================================
    // Project expenses & profitability
    // =====================================================================

    @GetMapping("/expenses")
    @PreAuthorize(READ)
    public ResponseEntity<Page<ProjectExpense>> getExpenses(@RequestParam(required = false) Long projectId,
                                                            @RequestParam(defaultValue = "0") int page,
                                                            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(projectFinanceService.getExpenses(projectId, page, size));
    }

    @PostMapping("/expenses")
    @PreAuthorize(WRITE)
    public ResponseEntity<ProjectExpense> addExpense(@RequestBody ProjectExpense expense) {
        return ResponseEntity.ok(projectFinanceService.addManualExpense(expense, currentUserService.getCurrentUser()));
    }

    @DeleteMapping("/expenses/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Void> deleteExpense(@PathVariable Long id) {
        projectFinanceService.deleteExpense(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/projects/{projectId}/sync-expenses")
    @PreAuthorize(WRITE)
    public ResponseEntity<Map<String, Object>> syncProjectExpenses(@PathVariable Long projectId) {
        return ResponseEntity.ok(projectFinanceService.syncProjectExpenses(projectId));
    }

    @GetMapping("/projects/{projectId}/profitability")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> getProjectProfitability(@PathVariable Long projectId) {
        return ResponseEntity.ok(projectFinanceService.getProjectProfitability(projectId));
    }

    @GetMapping("/profitability")
    @PreAuthorize(READ)
    public ResponseEntity<List<Map<String, Object>>> getAllProfitability() {
        return ResponseEntity.ok(projectFinanceService.getAllProjectProfitability());
    }

    // =====================================================================
    // Cash Book — consolidated money in / money out across every source
    // =====================================================================

    /** Unified cash register: customer + other income IN; supplier, contractor, payroll, project & overhead OUT. */
    @GetMapping("/cashbook")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> cashbook(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String direction,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String search) {
        LocalDate end = to != null ? to : LocalDate.now();
        LocalDate start = from != null ? from : end.withDayOfMonth(1);
        return ResponseEntity.ok(reportService.getCashbook(start, end, direction, source, search));
    }

    // =====================================================================
    // Company transactions — record other income & company overhead ("other charges")
    // =====================================================================

    @GetMapping("/company-transactions")
    @PreAuthorize(READ)
    public ResponseEntity<Page<CompanyTransaction>> getCompanyTransactions(
            @RequestParam(required = false) String direction,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(companyTransactionService.search(direction, category, from, to, search, page, size));
    }

    /** Suggested income / expense categories for the entry forms (free text is still accepted). */
    @GetMapping("/company-transactions/categories")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> companyTransactionCategories() {
        return ResponseEntity.ok(Map.of(
                "income", com.arudra.crm.service.CompanyTransactionService.INCOME_CATEGORIES,
                "expense", com.arudra.crm.service.CompanyTransactionService.EXPENSE_CATEGORIES));
    }

    @PostMapping("/company-transactions")
    @PreAuthorize(WRITE)
    public ResponseEntity<CompanyTransaction> addCompanyTransaction(@RequestBody CompanyTransaction txn) {
        return ResponseEntity.ok(companyTransactionService.record(txn, currentUserService.getCurrentUser()));
    }

    @DeleteMapping("/company-transactions/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Void> deleteCompanyTransaction(@PathVariable Long id) {
        companyTransactionService.delete(id);
        return ResponseEntity.noContent().build();
    }

    // =====================================================================
    // Recurring expense heads (rent, electricity, internet…)
    // =====================================================================

    @GetMapping("/recurring-expenses")
    @PreAuthorize(READ)
    public ResponseEntity<List<RecurringExpense>> getRecurringExpenses(
            @RequestParam(defaultValue = "false") boolean activeOnly) {
        return ResponseEntity.ok(companyTransactionService.listRecurring(activeOnly));
    }

    @GetMapping("/recurring-expenses/{id}/history")
    @PreAuthorize(READ)
    public ResponseEntity<List<CompanyTransaction>> getRecurringHistory(@PathVariable Long id) {
        return ResponseEntity.ok(companyTransactionService.recurringHistory(id));
    }

    @PostMapping("/recurring-expenses")
    @PreAuthorize(WRITE)
    public ResponseEntity<RecurringExpense> saveRecurringExpense(@RequestBody RecurringExpense head) {
        return ResponseEntity.ok(companyTransactionService.saveRecurring(head, currentUserService.getCurrentUser()));
    }

    @PutMapping("/recurring-expenses/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<RecurringExpense> updateRecurringExpense(@PathVariable Long id, @RequestBody RecurringExpense head) {
        head.setId(id);
        return ResponseEntity.ok(companyTransactionService.saveRecurring(head, currentUserService.getCurrentUser()));
    }

    @DeleteMapping("/recurring-expenses/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Void> deleteRecurringExpense(@PathVariable Long id) {
        companyTransactionService.deleteRecurring(id);
        return ResponseEntity.noContent().build();
    }

    // =====================================================================
    // Dashboard & reports
    // =====================================================================

    @GetMapping("/dashboard")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> getDashboard() {
        return ResponseEntity.ok(reportService.getDashboard());
    }

    @GetMapping("/reports/revenue")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> revenueReport(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(reportService.getRevenueReport(from, to));
    }

    @GetMapping("/reports/expenses")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> expenseReport(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(reportService.getExpenseReport(from, to));
    }

    @GetMapping("/reports/profit-loss")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> profitLoss(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(reportService.getProfitAndLoss(from, to));
    }

    @GetMapping("/reports/gst")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> gstReport(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(reportService.getGstReport(from, to));
    }

    @GetMapping("/reports/cash-flow")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> cashFlow(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(reportService.getCashFlow(from, to));
    }

    @GetMapping("/reports/purchase-vs-sales")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> purchaseVsSales(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return ResponseEntity.ok(reportService.getPurchaseVsSales(from, to));
    }
}
