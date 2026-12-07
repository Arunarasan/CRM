package com.arudra.crm.service;

import com.arudra.crm.dto.BundleRequests;
import com.arudra.crm.dto.CounterSaleRequest;
import com.arudra.crm.dto.InvoicePaymentSplit;
import com.arudra.crm.dto.lead.UserSummaryDTO;
import com.arudra.crm.entity.*;
import com.arudra.crm.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Enterprise Billing & Finance core: GST invoices, payment collection & allocation,
 * customer ledger, credit/debit notes, refunds and stage-wise payment schedules.
 * Supersedes (but does not break) the legacy BillingService — both operate on the
 * same invoice/payment tables; this service adds the accounting discipline
 * (immutable ledger, idempotent postings, status recalculation).
 */
@Service
public class FinanceService {

    /** Invoice statuses that still owe money and count toward outstanding. */
    public static final List<String> OPEN_INVOICE_STATUSES = List.of("GENERATED", "SENT", "PARTIAL", "OVERDUE");
    private static final List<String> NOT_REVENUE_STATUSES = List.of("DRAFT", "CANCELLED");

    @Autowired private InvoiceRepository invoiceRepository;
    @Autowired private InvoiceItemRepository invoiceItemRepository;
    @Autowired private CustomerPaymentRepository paymentRepository;
    @Autowired private ProjectPaymentRepository projectPaymentRepository;
    @Autowired private CreditDebitNoteRepository noteRepository;
    @Autowired private RefundRepository refundRepository;
    @Autowired private PaymentScheduleRepository scheduleRepository;
    @Autowired private CustomerLedgerEntryRepository ledgerRepository;
    @Autowired private CustomerRepository customerRepository;
    @Autowired private ProjectRepository projectRepository;
    @Autowired private QuotationRepository quotationRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private NotificationService notificationService;
    @Autowired private TimelineService timelineService;
    @Autowired private DocumentNumberService documentNumberService;
    @Autowired private InventoryService inventoryService;
    @Autowired private TaskService taskService;
    @Autowired private TaskLifecycleService taskLifecycleService;
    @Autowired private com.arudra.crm.repository.TaskRepository taskRepository;
    @Autowired private BundleService bundleService;
    @Autowired private com.arudra.crm.repository.BundleRepository bundleRepository;
    @Autowired private com.arudra.crm.repository.SalesReturnItemRepository returnItemRepository;

    // =====================================================================
    // Numbering — allocated atomically (see DocumentNumberService); the old
    // max(id)+1 scheme could mint duplicate numbers under concurrent creates.
    // =====================================================================

    private String nextInvoiceNumber() {
        return String.format("INV-%06d", documentNumberService.nextValue("INVOICE"));
    }

    private String nextPaymentNumber() {
        return String.format("PAY-%06d", documentNumberService.nextValue("PAYMENT"));
    }

    private String nextNoteNumber(String type) {
        String prefix = "CREDIT".equals(type) ? "CN-" : "DN-";
        return prefix + String.format("%06d", documentNumberService.nextValue("NOTE"));
    }

    private String nextRefundNumber() {
        return String.format("REF-%06d", documentNumberService.nextValue("REFUND"));
    }

    // =====================================================================
    // Invoices
    // =====================================================================

    public Page<Invoice> searchInvoices(String status, String invoiceType, Long customerId, Long projectId,
                                        LocalDate from, LocalDate to, String search, int page, int size) {
        String q = (search == null || search.isBlank()) ? null : search.trim();
        return invoiceRepository.search(emptyToNull(status), emptyToNull(invoiceType), customerId, projectId,
                from, to, q, PageRequest.of(page, size));
    }

    public Invoice getInvoice(Long id) {
        return invoiceRepository.findById(id).orElseThrow(() -> new RuntimeException("Invoice not found: " + id));
    }

    public List<InvoiceItem> getInvoiceItems(Long invoiceId) {
        return invoiceItemRepository.findByInvoiceId(invoiceId);
    }

    /**
     * Creates an invoice with full GST math: per-line tax, header discount applied
     * proportionally before tax, CGST/SGST vs IGST split, retention and round-off.
     */
    @Transactional
    public Invoice createInvoice(Invoice invoice, List<InvoiceItem> items) {
        if (items == null || items.isEmpty()) {
            throw new RuntimeException("Invoice needs at least one line item");
        }
        if (invoice.getCustomer() == null || invoice.getCustomer().getId() == null) {
            throw new RuntimeException("Invoice needs a customer");
        }
        invoice.setId(null);
        if (invoice.getBillTo() != null) invoice.getBillTo().normalise();
        invoice.setInvoiceNumber(nextInvoiceNumber());
        if (invoice.getDate() == null) invoice.setDate(LocalDate.now());
        if (invoice.getStatus() == null || invoice.getStatus().isBlank()) invoice.setStatus("DRAFT");

        computeTotals(invoice, items);

        Invoice saved = invoiceRepository.save(invoice);
        for (InvoiceItem item : items) {
            item.setId(null);
            item.setInvoice(saved);
            invoiceItemRepository.save(item);
        }
        if (!"DRAFT".equals(saved.getStatus())) {
            postInvoiceToLedger(saved);
        }
        if (saved.getPaymentSchedule() != null && saved.getPaymentSchedule().getId() != null) {
            scheduleRepository.findById(saved.getPaymentSchedule().getId()).ifPresent(s -> {
                s.setInvoice(saved);
                s.setStatus("INVOICED");
                scheduleRepository.save(s);
            });
        }
        notifyFinanceUsers("Invoice " + saved.getInvoiceNumber() + " created",
                "Invoice for ₹" + saved.getTotalAmount() + " created for " + saved.getCustomer().getName(),
                "INVOICE_GENERATED", "/finance/invoices/" + saved.getId());
        return saved;
    }

    // =====================================================================
    // Counter / walk-in sale
    // =====================================================================

    /** Employees a counter-sale installation task can be assigned to (id + name). */
    public List<UserSummaryDTO> getAssignableEmployees() {
        return userRepository.findAll().stream()
                .filter(u -> !Boolean.TRUE.equals(u.getIsDeleted()))
                .map(UserSummaryDTO::from)
                .toList();
    }

    /**
     * Creates a walk-in / counter-sale invoice: a project-less GST invoice for products sold over
     * the counter (optionally plus an installation charge). Resolves or creates the walk-in customer,
     * deducts inventory stock for catalogue lines, optionally collects payment on the spot, and — when
     * installation is requested — spins off a Task (assigned to a chosen employee, or left in the pool).
     */
    @Transactional
    public Invoice createCounterSale(CounterSaleRequest req, User user) {
        Customer customer = resolveCounterCustomer(req);

        Invoice invoice = new Invoice();
        invoice.setCustomer(customer);
        invoice.setInvoiceType("COUNTER_SALE");
        invoice.setGstType("IGST".equals(req.gstType) ? "IGST" : "CGST_SGST");
        invoice.setTaxInclusive(Boolean.TRUE.equals(req.taxInclusive));
        invoice.setDate(LocalDate.now());
        invoice.setPlaceOfSupply(emptyToNull(req.placeOfSupply));
        invoice.setDiscountType(req.discountType);
        invoice.setDiscountValue(req.discountValue);
        invoice.setNotes(emptyToNull(req.notes));
        invoice.setTerms(emptyToNull(req.terms));
        invoice.setStatus("GENERATED"); // a counter sale is a real, issued sale — not a draft

        List<InvoiceItem> items = new ArrayList<>();
        // The request line behind each product item (same order), so work bundles can find their bill line.
        Map<InvoiceItem, CounterSaleRequest.Item> sourceLines = new IdentityHashMap<>();
        if (req.items != null) {
            for (CounterSaleRequest.Item li : req.items) {
                if (li == null || li.description == null || li.description.isBlank()) continue;
                InvoiceItem item = new InvoiceItem();
                item.setDescription(li.description.trim());
                item.setHsnCode(emptyToNull(li.hsnCode));
                item.setUnit(emptyToNull(li.unit));
                item.setNotes(emptyToNull(li.notes));
                item.setImageUrl(emptyToNull(li.imageUrl));
                item.setQuantity(li.quantity == null || li.quantity < 1 ? 1 : li.quantity);
                item.setUnitPrice(li.unitPrice == null ? BigDecimal.ZERO : li.unitPrice);
                item.setGstRate(li.gstRate == null ? BigDecimal.ZERO : li.gstRate);
                item.setProductId(li.productId);
                item.setSourceWarehouseId(li.warehouseId); // per-line override; resolved below
                items.add(item);
                sourceLines.put(item, li);
            }
        }

        CounterSaleRequest.Installation inst = req.installation;
        boolean hasInstallation = inst != null && inst.enabled;
        if (hasInstallation && inst.charge != null && inst.charge.signum() > 0) {
            InvoiceItem line = new InvoiceItem();
            line.setDescription("Installation Charges");
            line.setUnit("Job");
            line.setQuantity(1);
            line.setUnitPrice(inst.charge);
            line.setGstRate(inst.gstRate == null ? BigDecimal.valueOf(18) : inst.gstRate);
            items.add(line);
        }
        CounterSaleRequest.Work work = req.work;
        boolean hasWork = work != null && work.enabled;
        if (hasWork && sourceLines.values().stream().noneMatch(li -> li.needsWork)) {
            throw new IllegalArgumentException("Tick at least one item that needs stitching / work");
        }
        if (hasWork && work.charge != null && work.charge.signum() > 0) {
            InvoiceItem line = new InvoiceItem();
            line.setDescription(workChargeLabel(work.workType));
            line.setUnit("Job");
            line.setQuantity(1);
            line.setUnitPrice(work.charge);
            line.setGstRate(work.gstRate == null ? BigDecimal.valueOf(5) : work.gstRate);
            items.add(line);
        }
        if (items.isEmpty()) {
            throw new RuntimeException("A counter sale needs at least one product or charge line");
        }

        invoice.setId(null);
        invoice.setInvoiceNumber(nextInvoiceNumber());
        computeTotals(invoice, items);
        Invoice saved = invoiceRepository.save(invoice);

        List<InvoiceItem> savedItems = new ArrayList<>();
        for (InvoiceItem item : items) {
            item.setId(null);
            item.setInvoice(saved);
            if (req.deductStock && item.getProductId() != null) {
                try {
                    Long warehouseId = item.getSourceWarehouseId() != null ? item.getSourceWarehouseId() : req.warehouseId;
                    Long usedWarehouse = inventoryService.sellStock(item.getProductId(), warehouseId, item.getQuantity(), saved.getId());
                    item.setSourceWarehouseId(usedWarehouse);
                } catch (Exception ex) {
                    // A stock hiccup must never block billing the customer at the counter.
                    item.setSourceWarehouseId(null);
                }
            }
            // save() may merge and hand back a different instance — keep the persisted one (it has the id).
            InvoiceItem persisted = invoiceItemRepository.save(item);
            CounterSaleRequest.Item source = sourceLines.remove(item);
            if (source != null) sourceLines.put(persisted, source);
            savedItems.add(persisted);
        }

        postInvoiceToLedger(saved);

        Task installTask = hasInstallation ? createInstallationTask(saved, customer, inst, hasWork) : null;

        if (hasWork) {
            // Installation on the bill → the orders are installed by that task's installer.
            createWorkBundles(saved, savedItems, sourceLines, work, installTask != null ? installTask.getId() : null, user);
        }

        if (req.collectNow) {
            BigDecimal balance = saved.getBalanceDue() != null ? saved.getBalanceDue() : saved.getTotalAmount();
            if (balance != null && balance.signum() > 0) {
                String method = (req.paymentMethod == null || req.paymentMethod.isBlank()) ? "CASH" : req.paymentMethod;
                // An advance pays part now; the rest is collected at pickup (bundle handover).
                BigDecimal pay = req.paidAmount != null && req.paidAmount.signum() > 0 && req.paidAmount.compareTo(balance) < 0
                        ? req.paidAmount : balance;
                markInvoicePaid(saved.getId(), List.of(new InvoicePaymentSplit(method, pay, null)), user);
            }
        }

        notifyFinanceUsers("Counter sale " + saved.getInvoiceNumber(),
                "Counter sale for ₹" + saved.getTotalAmount() + " billed to " + customer.getName(),
                "INVOICE_GENERATED", "/finance/invoices/" + saved.getId());
        return getInvoice(saved.getId());
    }

    /** Existing customer by id, else find-or-create a walk-in by phone/email, else a fresh record. */
    private Customer resolveCounterCustomer(CounterSaleRequest req) {
        if (req.customerId != null) {
            return customerRepository.findById(req.customerId)
                    .orElseThrow(() -> new RuntimeException("Customer not found: " + req.customerId));
        }
        String name = req.customerName == null ? "" : req.customerName.trim();
        String phone = emptyToNull(req.customerPhone);
        String email = emptyToNull(req.customerEmail);

        // Anonymous quick sale (no name, no contact): reuse one canonical walk-in customer
        // so repeated counter sales don't spawn duplicate rows.
        if (name.isEmpty() && phone == null && email == null) {
            return customerRepository
                    .findFirstByNameIgnoreCaseAndCustomerSegmentAndIsDeletedFalseOrderByIdAsc(WALK_IN_CUSTOMER_NAME, "WALK_IN")
                    .orElseGet(() -> newWalkInCustomer(WALK_IN_CUSTOMER_NAME, null, null));
        }
        if (name.isEmpty()) name = WALK_IN_CUSTOMER_NAME; // contact given but no name typed

        Customer existing = null;
        if (email != null) {
            existing = customerRepository.findFirstByEmailIgnoreCaseAndIsDeletedFalseOrderByIdAsc(email).orElse(null);
        }
        if (existing == null && phone != null) {
            existing = customerRepository.findFirstByPhoneAndIsDeletedFalseOrderByIdAsc(phone).orElse(null);
        }
        if (existing != null) return existing;

        return newWalkInCustomer(name, email, phone);
    }

    private static final String WALK_IN_CUSTOMER_NAME = "Walk-in Customer";

    private Customer newWalkInCustomer(String name, String email, String phone) {
        Customer c = new Customer();
        c.setName(name);
        if (email != null) c.setEmail(email);
        if (phone != null) c.setPhone(phone);
        c.setCustomerType("Individual");
        c.setCustomerSegment("WALK_IN");
        c.setStatus("Active");
        c.setCustomerSince(LocalDate.now());
        c.setCustomerCode("CUST-" + System.currentTimeMillis());
        return customerRepository.save(c);
    }

    private static String workChargeLabel(String workType) {
        String t = workType == null ? "STITCHING" : workType.trim().toUpperCase();
        return switch (t) {
            case "MAKING" -> "Making Charges";
            case "FITTING" -> "Fitting Charges";
            case "OTHER" -> "Work Charges";
            default -> "Stitching Charges";
        };
    }

    /** Packs the counter-sale lines flagged {@code needsWork} into stickered bundles. */
    private void createWorkBundles(Invoice invoice, List<InvoiceItem> items,
                                   Map<InvoiceItem, CounterSaleRequest.Item> sourceLines,
                                   CounterSaleRequest.Work work, Long installTaskId, User user) {
        int count = work.bundleCount == null || work.bundleCount < 1 ? 1 : Math.min(work.bundleCount, 50);
        List<BundleRequests.BundleSpec> bundles = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            BundleRequests.BundleSpec spec = new BundleRequests.BundleSpec();
            spec.items = new ArrayList<>();
            bundles.add(spec);
        }
        for (InvoiceItem item : items) {
            CounterSaleRequest.Item li = sourceLines.get(item);
            if (li == null || !li.needsWork) continue;
            int no = li.bundleNo == null ? 1 : Math.max(1, Math.min(li.bundleNo, count));
            BundleRequests.ItemSpec is = new BundleRequests.ItemSpec();
            is.invoiceItemId = item.getId();
            is.workSpec = li.workSpec;
            is.notes = li.workNotes;
            bundles.get(no - 1).items.add(is);
        }
        bundles.removeIf(b -> b.items.isEmpty()); // a bundle number nobody put anything in

        BundleRequests.Create req = new BundleRequests.Create();
        req.invoiceId = invoice.getId();
        req.workType = work.workType;
        req.dueDate = work.dueDate;
        req.priority = work.priority;
        req.resourceType = work.resourceType;
        req.resourceId = work.resourceId;
        req.handoverMode = work.handoverMode;
        req.installTaskId = installTaskId;
        req.notes = work.notes;
        req.bundles = bundles;
        bundleService.create(req, user);
    }

    private Task createInstallationTask(Invoice invoice, Customer customer, CounterSaleRequest.Installation inst,
                                        boolean withOrders) {
        Task task = new Task();
        task.setTaskName("Installation — " + invoice.getInvoiceNumber() + " (" + customer.getName() + ")");
        task.setStatus("PENDING");
        task.setPriority("MEDIUM");
        task.setSource("MANUAL");
        task.setInvoiceId(invoice.getId());
        task.setCustomerId(customer.getId());

        StringBuilder desc = new StringBuilder("Product installation for counter sale " + invoice.getInvoiceNumber() + ".");
        if (customer.getPhone() != null && !customer.getPhone().isBlank()) {
            desc.append(" Customer contact: ").append(customer.getPhone()).append('.');
        }
        if (withOrders) desc.append(" Take the stitched order once it is Completed, install it, then tap Mark Installed.");
        if (inst.notes != null && !inst.notes.isBlank()) desc.append('\n').append(inst.notes.trim());
        task.setDescription(desc.toString());

        if (inst.scheduledDate != null && !inst.scheduledDate.isBlank()) {
            try { task.setDueDate(LocalDate.parse(inst.scheduledDate.trim())); } catch (Exception ignored) { /* leave unset */ }
        }
        if (inst.employeeId != null) {
            userRepository.findById(inst.employeeId).ifPresent(task::setAssignedEmployee);
            task.setAssignmentType("SINGLE_EMPLOYEE");
        } else {
            task.setAssignmentType("TEAM"); // unassigned pool — any eligible employee can pick it up
        }
        return taskService.createTask(task); // seeds a checklist + notifies the assignee (if any)
    }

    /**
     * Raise a real Billing invoice for a PAID post-completion service work (see
     * ProjectServiceWarrantyService). One service-charge line billed to the project's customer, issued
     * as GENERATED and posted to the ledger like any other sale — so it flows into finance/outstanding.
     */
    @Transactional
    public Invoice createServiceInvoice(ServiceRequest sr, BigDecimal chargeAmount, BigDecimal gstRate,
                                        String gstType, boolean collectNow, String paymentMethod, User user) {
        return createServiceInvoice(sr, chargeAmount, gstRate, gstType, false, collectNow, paymentMethod, user);
    }

    /** {@code taxInclusive} = the charge amount already includes GST. */
    @Transactional
    public Invoice createServiceInvoice(ServiceRequest sr, BigDecimal chargeAmount, BigDecimal gstRate,
                                        String gstType, boolean taxInclusive, boolean collectNow, String paymentMethod, User user) {
        if (sr.getCustomer() == null) {
            throw new RuntimeException("Service work has no customer to bill");
        }
        if (chargeAmount == null || chargeAmount.signum() <= 0) {
            throw new RuntimeException("A service charge amount greater than zero is required");
        }

        Invoice invoice = new Invoice();
        invoice.setCustomer(sr.getCustomer());
        if (sr.getProject() != null) invoice.setProject(sr.getProject());
        invoice.setInvoiceType("SERVICE");
        invoice.setGstType("IGST".equals(gstType) ? "IGST" : "CGST_SGST");
        invoice.setTaxInclusive(taxInclusive);
        invoice.setDate(LocalDate.now());
        invoice.setStatus("GENERATED");
        invoice.setNotes("Post-completion service: " + sr.getSubject());

        InvoiceItem line = new InvoiceItem();
        line.setDescription("Service — " + sr.getSubject());
        line.setUnit("Job");
        line.setQuantity(1);
        line.setUnitPrice(chargeAmount);
        line.setGstRate(gstRate == null ? BigDecimal.valueOf(18) : gstRate);
        List<InvoiceItem> items = new ArrayList<>(List.of(line));

        invoice.setInvoiceNumber(nextInvoiceNumber());
        computeTotals(invoice, items);
        Invoice saved = invoiceRepository.save(invoice);
        for (InvoiceItem item : items) {
            item.setId(null);
            item.setInvoice(saved);
            invoiceItemRepository.save(item);
        }
        postInvoiceToLedger(saved);

        if (collectNow) {
            BigDecimal balance = saved.getBalanceDue() != null ? saved.getBalanceDue() : saved.getTotalAmount();
            if (balance != null && balance.signum() > 0) {
                String method = (paymentMethod == null || paymentMethod.isBlank()) ? "CASH" : paymentMethod;
                markInvoicePaid(saved.getId(), List.of(new InvoicePaymentSplit(method, balance, null)), user);
            }
        }

        notifyFinanceUsers("Service invoice " + saved.getInvoiceNumber(),
                "Service charge of ₹" + saved.getTotalAmount() + " billed to " + sr.getCustomer().getName(),
                "INVOICE_GENERATED", "/finance/invoices/" + saved.getId());
        return getInvoice(saved.getId());
    }

    /** Recomputes an existing DRAFT invoice's lines and totals (issued invoices are immutable). */
    @Transactional
    public Invoice updateDraftInvoice(Long id, Invoice changes, List<InvoiceItem> items) {
        Invoice invoice = getInvoice(id);
        if (!"DRAFT".equals(invoice.getStatus())) {
            throw new RuntimeException("Only DRAFT invoices can be edited; issue a credit/debit note instead");
        }
        invoice.setDate(changes.getDate() != null ? changes.getDate() : invoice.getDate());
        invoice.setDueDate(changes.getDueDate());
        invoice.setInvoiceType(changes.getInvoiceType() != null ? changes.getInvoiceType() : invoice.getInvoiceType());
        invoice.setPaymentStage(changes.getPaymentStage());
        invoice.setDiscountType(changes.getDiscountType());
        invoice.setDiscountValue(changes.getDiscountValue());
        invoice.setGstType(changes.getGstType() != null ? changes.getGstType() : invoice.getGstType());
        if (changes.getTaxInclusive() != null) invoice.setTaxInclusive(changes.getTaxInclusive());
        invoice.setRetentionPercent(changes.getRetentionPercent());
        invoice.setPlaceOfSupply(changes.getPlaceOfSupply());
        if (changes.getBillTo() != null) {
            changes.getBillTo().normalise();
            invoice.setBillTo(changes.getBillTo());
        }
        invoice.setNotes(changes.getNotes());
        invoice.setTerms(changes.getTerms());
        if (changes.getProject() != null) invoice.setProject(changes.getProject());
        if (changes.getQuotation() != null) invoice.setQuotation(changes.getQuotation());
        if (changes.getBoq() != null) invoice.setBoq(changes.getBoq());

        if (items != null && !items.isEmpty()) {
            invoiceItemRepository.deleteAll(invoiceItemRepository.findByInvoiceId(id));
            computeTotals(invoice, items);
            Invoice saved = invoiceRepository.save(invoice);
            for (InvoiceItem item : items) {
                item.setId(null);
                item.setInvoice(saved);
                invoiceItemRepository.save(item);
            }
            return saved;
        }
        computeTotals(invoice, invoiceItemRepository.findByInvoiceId(id));
        return invoiceRepository.save(invoice);
    }

    @Transactional
    public Invoice updateInvoiceTerms(Long id, String terms, String notes) {
        Invoice invoice = getInvoice(id);
        if ("CANCELLED".equals(invoice.getStatus())) {
            throw new RuntimeException("A cancelled invoice can't be edited");
        }
        invoice.setTerms(terms == null || terms.isBlank() ? null : terms.trim());
        invoice.setNotes(notes == null || notes.isBlank() ? null : notes.trim());
        return invoiceRepository.save(invoice);
    }

    /**
     * Edits an issued counter-sale bill: lines, prices, GST mode, discount, notes and terms.
     * Stock is adjusted by the difference per product, the ledger gets a credit/debit adjustment
     * (never a rewrite), and payment state is re-derived. Refused when a stitching/work bundle exists,
     * when a product return was taken against the bill, or when the new total is below what is paid.
     */
    @Transactional
    public Invoice updateCounterSale(Long id, CounterSaleRequest req, User user) {
        Invoice invoice = getInvoice(id);
        if (!"COUNTER_SALE".equals(invoice.getInvoiceType())) {
            throw new RuntimeException("Only counter-sale bills can be edited here");
        }
        if ("CANCELLED".equals(invoice.getStatus())) throw new RuntimeException("A cancelled bill can't be edited");
        if (req.editReason == null || req.editReason.isBlank()) throw new RuntimeException("A reason for the edit is required");
        if (bundleRepository.findByInvoiceIdAndIsDeletedFalseOrderByBundleNoAsc(id).stream()
                .anyMatch(b -> !"CANCELLED".equals(b.getStatus()))) {
            throw new RuntimeException("This bill has stitching/work orders — cancel them (or the bill) before editing the lines");
        }
        List<InvoiceItem> oldItems = invoiceItemRepository.findByInvoiceId(id);
        for (InvoiceItem it : oldItems) {
            if (returnItemRepository.totalReturnedForInvoiceItem(it.getId()) > 0) {
                throw new RuntimeException("A product return was taken against this bill — it can't be edited");
            }
        }

        List<InvoiceItem> items = new ArrayList<>();
        List<CounterSaleRequest.Item> srcs = new ArrayList<>();
        if (req.items != null) {
            for (CounterSaleRequest.Item li : req.items) {
                if (li == null || li.description == null || li.description.isBlank()) continue;
                InvoiceItem item = new InvoiceItem();
                item.setDescription(li.description.trim());
                item.setHsnCode(emptyToNull(li.hsnCode));
                item.setUnit(emptyToNull(li.unit));
                item.setNotes(emptyToNull(li.notes));
                item.setImageUrl(emptyToNull(li.imageUrl));
                item.setQuantity(li.quantity == null || li.quantity < 1 ? 1 : li.quantity);
                item.setUnitPrice(li.unitPrice == null ? BigDecimal.ZERO : li.unitPrice);
                item.setGstRate(li.gstRate == null ? BigDecimal.ZERO : li.gstRate);
                item.setProductId(li.productId);
                items.add(item);
                srcs.add(li);
            }
        }
        if (items.isEmpty()) throw new RuntimeException("A bill needs at least one line");

        BigDecimal oldTotal = invoice.getTotalAmount() == null ? BigDecimal.ZERO : invoice.getTotalAmount();
        BigDecimal paid = invoice.getAmountPaid() == null ? BigDecimal.ZERO : invoice.getAmountPaid();

        invoice.setGstType("IGST".equals(req.gstType) ? "IGST" : "CGST_SGST");
        invoice.setTaxInclusive(Boolean.TRUE.equals(req.taxInclusive));
        invoice.setPlaceOfSupply(emptyToNull(req.placeOfSupply));
        invoice.setDiscountType(req.discountType);
        invoice.setDiscountValue(req.discountValue);
        invoice.setNotes(emptyToNull(req.notes));
        invoice.setTerms(emptyToNull(req.terms));
        computeTotals(invoice, items);
        BigDecimal newTotal = invoice.getTotalAmount();
        if (newTotal.compareTo(paid) < 0) {
            throw new RuntimeException("New total ₹" + newTotal + " is less than the ₹" + paid
                    + " already paid — refund the difference first, then edit");
        }

        // Customer: only when one was supplied; a bill with payments stays with the customer who paid.
        Customer oldCustomer = invoice.getCustomer();
        boolean custGiven = req.customerId != null || emptyToNull(req.customerName) != null
                || emptyToNull(req.customerPhone) != null || emptyToNull(req.customerEmail) != null;
        Customer newCustomer = custGiven ? resolveCounterCustomer(req) : oldCustomer;
        boolean custChanged = newCustomer != null && oldCustomer != null && !newCustomer.getId().equals(oldCustomer.getId());
        if (custChanged && paid.signum() > 0) {
            throw new RuntimeException("Payments are recorded on this bill — the customer can't be changed");
        }

        // Stock: adjust by the per-product difference (old deducted qty vs the qty now wanted).
        Map<Long, Integer> oldQty = new LinkedHashMap<>();
        Map<Long, Long> oldWh = new HashMap<>();
        for (InvoiceItem it : oldItems) {
            if (it.getProductId() != null && it.getSourceWarehouseId() != null) {
                oldQty.merge(it.getProductId(), it.getQuantity(), Integer::sum);
                oldWh.putIfAbsent(it.getProductId(), it.getSourceWarehouseId());
            }
        }
        Map<Long, Integer> newQty = new LinkedHashMap<>();
        Map<Long, Long> reqWh = new HashMap<>();
        for (int i = 0; i < items.size(); i++) {
            InvoiceItem it = items.get(i);
            if (it.getProductId() == null) continue;
            newQty.merge(it.getProductId(), it.getQuantity(), Integer::sum);
            CounterSaleRequest.Item src = srcs.get(i);
            Long wh = src != null && src.warehouseId != null ? src.warehouseId : req.warehouseId;
            if (wh != null) reqWh.putIfAbsent(it.getProductId(), wh);
        }
        Map<Long, Long> finalWh = new HashMap<>();
        Set<Long> products = new LinkedHashSet<>(oldQty.keySet());
        products.addAll(newQty.keySet());
        for (Long pid : products) {
            int before = oldQty.getOrDefault(pid, 0);
            int after = req.deductStock ? newQty.getOrDefault(pid, 0) : 0;
            Long wh = oldWh.get(pid);
            try {
                if (after > before) {
                    Long used = inventoryService.sellStock(pid, wh != null ? wh : reqWh.get(pid), after - before, id);
                    if (wh == null) wh = used;
                } else if (after < before && wh != null) {
                    inventoryService.reverseSaleStock(pid, wh, before - after, id);
                }
            } catch (Exception ex) {
                // a stock hiccup never blocks the bill; the line just stays untracked
            }
            if (after > 0 && wh != null) finalWh.put(pid, wh);
        }

        invoiceItemRepository.deleteAll(oldItems);
        Invoice saved = invoiceRepository.save(invoice);
        for (InvoiceItem item : items) {
            item.setId(null);
            item.setInvoice(saved);
            if (item.getProductId() != null) item.setSourceWarehouseId(finalWh.get(item.getProductId()));
            invoiceItemRepository.save(item);
        }

        if (custChanged) {
            saved.setCustomer(newCustomer);
            saved = invoiceRepository.save(saved);
            if (!"DRAFT".equals(saved.getStatus())) {
                String why = "Invoice " + saved.getInvoiceNumber() + " customer changed (" + req.editReason.trim() + ")";
                postLedger(oldCustomer, saved.getProject(), LocalDate.now(), "CREDIT_NOTE", "INVOICE_EDIT", id,
                        saved.getInvoiceNumber(), why, BigDecimal.ZERO, oldTotal);
                postLedger(newCustomer, saved.getProject(), LocalDate.now(), "DEBIT_NOTE", "INVOICE_EDIT", id,
                        saved.getInvoiceNumber(), why, newTotal, BigDecimal.ZERO);
            }
        } else if (!"DRAFT".equals(saved.getStatus()) && newTotal.compareTo(oldTotal) != 0) {
            BigDecimal diff = newTotal.subtract(oldTotal);
            boolean up = diff.signum() > 0;
            postLedger(saved.getCustomer(), saved.getProject(), LocalDate.now(), up ? "DEBIT_NOTE" : "CREDIT_NOTE",
                    "INVOICE_EDIT", id, saved.getInvoiceNumber(),
                    "Invoice " + saved.getInvoiceNumber() + " edited (" + req.editReason.trim() + ")",
                    up ? diff : BigDecimal.ZERO, up ? BigDecimal.ZERO : diff.negate());
        }
        recalculateInvoice(id);
        notifyFinanceUsers("Counter sale " + saved.getInvoiceNumber() + " edited",
                "Total ₹" + oldTotal + " → ₹" + newTotal + ": " + req.editReason.trim(),
                "INVOICE_GENERATED", "/finance/invoices/" + id);
        return getInvoice(id);
    }

    private void computeTotals(Invoice invoice, List<InvoiceItem> items) {
        // "Prices include GST": the typed rate (kept in unitPriceIncl) contains GST, so the line's taxable
        // rate is worked out of it. unitPrice always holds the before-GST rate, so reports stay correct.
        boolean inclusive = Boolean.TRUE.equals(invoice.getTaxInclusive());
        BigDecimal subTotal = BigDecimal.ZERO;
        BigDecimal grossIncl = BigDecimal.ZERO;
        for (InvoiceItem item : items) {
            if (item.getGstRate() == null) item.setGstRate(BigDecimal.ZERO);
            BigDecimal qty = BigDecimal.valueOf(item.getQuantity());
            if (inclusive) {
                BigDecimal incl = item.getUnitPriceIncl() != null ? item.getUnitPriceIncl() : item.getUnitPrice();
                item.setUnitPriceIncl(incl.setScale(2, RoundingMode.HALF_UP));
                item.setUnitPrice(com.arudra.crm.util.GstMath.exclusiveOf(incl, item.getGstRate(), 4));
                grossIncl = grossIncl.add(item.getUnitPriceIncl().multiply(qty));
            } else {
                item.setUnitPriceIncl(null);
            }
            BigDecimal lineTotal = item.getUnitPrice().multiply(qty);
            BigDecimal lineGst = lineTotal.multiply(item.getGstRate()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            item.setTotalPrice(inclusive ? item.getUnitPriceIncl().multiply(qty).setScale(2, RoundingMode.HALF_UP)
                    : lineTotal.add(lineGst).setScale(2, RoundingMode.HALF_UP));
            subTotal = subTotal.add(lineTotal);
        }
        subTotal = subTotal.setScale(2, RoundingMode.HALF_UP);

        BigDecimal discount = BigDecimal.ZERO;
        if (invoice.getDiscountValue() != null && invoice.getDiscountValue().signum() > 0) {
            if ("PERCENTAGE".equals(invoice.getDiscountType())) {
                discount = subTotal.multiply(invoice.getDiscountValue()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            } else if (inclusive && grossIncl.signum() > 0) {
                // A flat discount on GST-inclusive prices comes off the with-GST amount: take its before-GST share.
                discount = invoice.getDiscountValue().multiply(subTotal).divide(grossIncl, 2, RoundingMode.HALF_UP);
            } else {
                discount = invoice.getDiscountValue();
            }
        }
        if (discount.compareTo(subTotal) > 0) discount = subTotal;
        BigDecimal taxableValue = subTotal.subtract(discount);

        // GST on the discounted taxable value, scaling each line's tax proportionally.
        BigDecimal totalGst = BigDecimal.ZERO;
        for (InvoiceItem item : items) {
            BigDecimal lineTotal = item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity()));
            BigDecimal share = subTotal.signum() == 0 ? BigDecimal.ZERO
                    : lineTotal.divide(subTotal, 6, RoundingMode.HALF_UP);
            BigDecimal lineTaxable = taxableValue.multiply(share);
            totalGst = totalGst.add(lineTaxable.multiply(item.getGstRate()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
        }
        totalGst = totalGst.setScale(2, RoundingMode.HALF_UP);

        invoice.setSubTotal(subTotal);
        invoice.setDiscountAmount(discount);
        invoice.setGstAmount(totalGst);
        if ("IGST".equals(invoice.getGstType())) {
            invoice.setIgstAmount(totalGst);
            invoice.setCgstAmount(BigDecimal.ZERO);
            invoice.setSgstAmount(BigDecimal.ZERO);
        } else {
            BigDecimal half = totalGst.divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
            invoice.setCgstAmount(half);
            invoice.setSgstAmount(totalGst.subtract(half));
            invoice.setIgstAmount(BigDecimal.ZERO);
        }

        BigDecimal rawTotal = taxableValue.add(totalGst);
        BigDecimal rounded = rawTotal.setScale(0, RoundingMode.HALF_UP);
        invoice.setRoundOff(rounded.subtract(rawTotal).setScale(2, RoundingMode.HALF_UP));
        invoice.setTotalAmount(rounded.setScale(2, RoundingMode.HALF_UP));

        if (invoice.getRetentionPercent() != null && invoice.getRetentionPercent().signum() > 0) {
            invoice.setRetentionAmount(invoice.getTotalAmount().multiply(invoice.getRetentionPercent())
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
        } else {
            invoice.setRetentionAmount(BigDecimal.ZERO);
        }
        invoice.setBalanceDue(invoice.getTotalAmount().subtract(invoice.getAmountPaid() == null ? BigDecimal.ZERO : invoice.getAmountPaid()));
    }

    /** DRAFT -> GENERATED: the invoice becomes a real receivable and hits the ledger. */
    @Transactional
    public Invoice issueInvoice(Long id) {
        Invoice invoice = getInvoice(id);
        if (!"DRAFT".equals(invoice.getStatus())) return invoice;
        invoice.setStatus("GENERATED");
        Invoice saved = invoiceRepository.save(invoice);
        postInvoiceToLedger(saved);
        return saved;
    }

    @Transactional
    public Invoice markSent(Long id) {
        Invoice invoice = getInvoice(id);
        if ("DRAFT".equals(invoice.getStatus())) {
            issueInvoice(id);
            invoice = getInvoice(id);
        }
        if (List.of("GENERATED", "OVERDUE").contains(invoice.getStatus())) {
            invoice.setStatus("SENT");
        }
        invoice.setSentAt(LocalDateTime.now());
        return invoiceRepository.save(invoice);
    }

    @Transactional
    public Invoice cancelInvoice(Long id, String reason) {
        Invoice invoice = getInvoice(id);
        if ("CANCELLED".equals(invoice.getStatus())) {
            return invoice; // already cancelled — don't re-post the reversal or re-add stock
        }
        if ("PAID".equals(invoice.getStatus())) {
            throw new IllegalStateException("A fully paid invoice cannot be cancelled; issue a credit note or refund");
        }
        if (invoice.getAmountPaid() != null && invoice.getAmountPaid().signum() > 0) {
            throw new IllegalStateException("Invoice has payments recorded against it; issue a credit note instead");
        }
        requireNoProductReturn(id);
        return applyCancel(invoice, reason);
    }

    /** The cancel itself (orders, installation task, stock, ledger, schedule); callers check it is allowed. */
    private Invoice applyCancel(Invoice invoice, String reason) {
        Long id = invoice.getId();
        boolean wasPosted = !"DRAFT".equals(invoice.getStatus());
        invoice.setStatus("CANCELLED");
        invoice.setCancelledReason(reason);
        invoice.setBalanceDue(BigDecimal.ZERO);
        Invoice saved = invoiceRepository.save(invoice);
        bundleService.cancelForInvoice(saved.getId(), reason);
        cancelInstallationTasks(saved.getId());
        // Put counter-sale stock back on cancellation (each product line remembers its warehouse).
        if ("COUNTER_SALE".equals(saved.getInvoiceType())) {
            for (InvoiceItem item : invoiceItemRepository.findByInvoiceId(saved.getId())) {
                if (item.getProductId() != null && item.getSourceWarehouseId() != null) {
                    try {
                        inventoryService.reverseSaleStock(item.getProductId(), item.getSourceWarehouseId(),
                                item.getQuantity(), saved.getId());
                    } catch (Exception ignored) { /* audit-only reversal; don't block the cancel */ }
                }
            }
        }
        if (wasPosted && !ledgerRepository.existsByReferenceTypeAndReferenceIdAndEntryType("INVOICE", id, "REVERSAL")) {
            postLedger(saved.getCustomer(), saved.getProject(), LocalDate.now(), "REVERSAL", "INVOICE", id,
                    saved.getInvoiceNumber(), "Invoice " + saved.getInvoiceNumber() + " cancelled" +
                            (reason == null ? "" : ": " + reason),
                    BigDecimal.ZERO, saved.getTotalAmount());
        }
        if (saved.getPaymentSchedule() != null) {
            scheduleRepository.findById(saved.getPaymentSchedule().getId()).ifPresent(s -> {
                s.setInvoice(null);
                s.setStatus("PENDING");
                scheduleRepository.save(s);
            });
        }
        notifyFinanceUsers("Invoice " + saved.getInvoiceNumber() + " cancelled",
                "Cancelled" + (reason == null ? "" : ": " + reason), "INVOICE_CANCELLED",
                "/finance/invoices/" + saved.getId());
        return saved;
    }

    /** What deleting a bill would touch — shown to the admin before they confirm. */
    public Map<String, Object> deleteImpact(Long id) {
        Invoice invoice = getInvoice(id);
        int paymentCount = 0;
        BigDecimal paymentTotal = BigDecimal.ZERO;
        for (CustomerPayment p : paymentRepository.findByInvoiceId(id)) {
            if (Boolean.TRUE.equals(p.getIsDeleted())) continue;
            paymentCount++;
            if ("CONFIRMED".equals(p.getStatus())) paymentTotal = paymentTotal.add(p.getAmount());
        }
        boolean restock = "COUNTER_SALE".equals(invoice.getInvoiceType()) && !"CANCELLED".equals(invoice.getStatus())
                && invoiceItemRepository.findByInvoiceId(id).stream()
                    .anyMatch(i -> i.getProductId() != null && i.getSourceWarehouseId() != null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("paymentCount", paymentCount);
        out.put("paymentTotal", paymentTotal);
        out.put("orderCodes", bundleRepository.findByInvoiceIdAndIsDeletedFalseOrderByBundleNoAsc(id).stream()
                .map(com.arudra.crm.entity.Bundle::getCode).toList());
        out.put("restock", restock);
        out.put("installationTasks", openInstallationTasks(id).size());
        out.put("blockedReason", deleteBlockedReason(invoice));
        return out;
    }

    /**
     * Deletes a wrongly made bill: it is cancelled (stock back, ledger reversed), its orders and open
     * installation task are removed, and it is hidden. Nothing is erased — the row keeps the remark and
     * who deleted it. With {@code removePayments} the money recorded on it is deleted too; otherwise it
     * stays in Payments, unlinked, ready to link to the right bill.
     */
    @Transactional
    public void deleteInvoice(Long id, String remark, boolean removePayments, User user) {
        if (remark == null || remark.isBlank()) throw new IllegalArgumentException("A remark is required to delete an invoice");
        Invoice invoice = getInvoice(id);
        if (Boolean.TRUE.equals(invoice.getIsDeleted())) return;
        String blocked = deleteBlockedReason(invoice);
        if (blocked != null) throw new IllegalStateException(blocked);
        String why = "Deleted: " + remark.trim();

        for (CustomerPayment p : paymentRepository.findByInvoiceId(id)) {
            if (Boolean.TRUE.equals(p.getIsDeleted())) continue;
            if (removePayments) {
                deletePayment(p.getId(), "Bill " + invoice.getInvoiceNumber() + " deleted: " + remark.trim(), user);
            } else {
                p.setInvoice(null);
                paymentRepository.save(p);
            }
        }
        for (CreditDebitNote n : noteRepository.findByInvoiceId(id)) {
            if ("ACTIVE".equals(n.getStatus()) && !Boolean.TRUE.equals(n.getIsDeleted())) cancelNote(n.getId());
        }

        boolean draft = "DRAFT".equals(invoice.getStatus());
        if (!draft && !"CANCELLED".equals(invoice.getStatus())) {
            recalculateInvoice(id);
            invoice = applyCancel(getInvoice(id), why);
        }
        bundleService.deleteForInvoice(id, why, user);
        cancelInstallationTasks(id);

        invoice.setShareOnQuote(false);
        invoice.setIsDeleted(true);
        invoice.setDeletedAt(LocalDateTime.now());
        invoice.setDeletedBy(user == null ? null : user.getEmail());
        if (draft) invoice.setCancelledReason(why);
        invoiceRepository.save(invoice);
        if (invoice.getPaymentSchedule() != null && draft) {
            scheduleRepository.findById(invoice.getPaymentSchedule().getId()).ifPresent(s -> {
                s.setInvoice(null);
                s.setStatus("PENDING");
                scheduleRepository.save(s);
            });
        }
    }

    private String deleteBlockedReason(Invoice invoice) {
        if (!"CANCELLED".equals(invoice.getStatus()) && hasProductReturn(invoice.getId())) {
            return "A product return was taken against this bill — it can't be deleted";
        }
        if (refundRepository.findByInvoiceIdAndIsDeletedFalse(invoice.getId()).stream()
                .anyMatch(r -> !"REJECTED".equals(r.getStatus()))) {
            return "A refund is recorded against this bill — it can't be deleted";
        }
        return null;
    }

    private boolean hasProductReturn(Long invoiceId) {
        return invoiceItemRepository.findByInvoiceId(invoiceId).stream()
                .anyMatch(i -> returnItemRepository.totalReturnedForInvoiceItem(i.getId()) > 0);
    }

    /** A return already put goods back and credited the customer; cancelling on top would do both twice. */
    private void requireNoProductReturn(Long invoiceId) {
        if (hasProductReturn(invoiceId)) {
            throw new IllegalStateException("A product return was taken against this bill — it can't be cancelled");
        }
    }

    private List<Task> openInstallationTasks(Long invoiceId) {
        return taskRepository.findByInvoiceIdAndSource(invoiceId, "MANUAL").stream()
                .filter(t -> !"COMPLETED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus()))
                .toList();
    }

    private void cancelInstallationTasks(Long invoiceId) {
        openInstallationTasks(invoiceId).forEach(taskLifecycleService::cancel);
    }

    /** Show / hide an issued invoice on the customer's quotation link; keeps the PDF snapshot sent with it. */
    @Transactional
    public Invoice setQuoteShare(Long id, boolean enabled, String pdfUrl) {
        Invoice invoice = getInvoice(id);
        if (enabled) {
            if ("DRAFT".equals(invoice.getStatus()) || "CANCELLED".equals(invoice.getStatus())) {
                throw new RuntimeException("Issue the invoice before showing it on the quotation link");
            }
            if (invoice.getQuotation() == null && invoice.getProject() == null) {
                throw new RuntimeException("This invoice has no project or quotation to show it under");
            }
            if (pdfUrl != null && !pdfUrl.isBlank()) invoice.setSharePdfUrl(pdfUrl.trim());
        }
        invoice.setShareOnQuote(enabled);
        return invoiceRepository.save(invoice);
    }

    /**
     * Raises an advance invoice from an approved quotation (idempotent — an existing non-cancelled
     * advance invoice for the quotation is returned as-is). Only ever called on a user's request.
     */
    @Transactional
    public Invoice generateFromQuotation(Long quotationId, BigDecimal advancePercent, boolean draft) {
        Quotation quotation = quotationRepository.findById(quotationId)
                .orElseThrow(() -> new RuntimeException("Quotation not found: " + quotationId));
        for (Invoice existing : invoiceRepository.findByQuotationIdAndInvoiceType(quotationId, "ADVANCE")) {
            if (!"CANCELLED".equals(existing.getStatus())) return existing;
        }
        if (quotation.getGrandTotal() == null || quotation.getGrandTotal().signum() <= 0) {
            throw new RuntimeException("Quotation has no value to invoice");
        }
        BigDecimal pct = advancePercent == null ? BigDecimal.valueOf(20) : advancePercent;
        BigDecimal amount = quotation.getGrandTotal().multiply(pct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);

        Invoice invoice = new Invoice();
        invoice.setCustomer(quotation.getCustomer());
        invoice.setProject(quotation.getProject());
        invoice.setQuotation(quotation);
        invoice.setBoq(quotation.getBoq());
        invoice.setInvoiceType("ADVANCE");
        invoice.setPaymentStage("QUOTATION_ADVANCE");
        invoice.setDate(LocalDate.now());
        invoice.setDueDate(LocalDate.now().plusDays(7));
        invoice.setStatus(draft ? "DRAFT" : "GENERATED");
        invoice.setTerms(quotation.getTermsAndConditions());

        InvoiceItem item = new InvoiceItem();
        item.setDescription("Advance (" + pct.stripTrailingZeros().toPlainString() + "%) against quotation "
                + quotation.getQuotationNumber());
        item.setQuantity(1);
        item.setUnitPrice(amount);
        item.setGstRate(BigDecimal.ZERO); // advance billed as lump sum; tax settles on progress/final invoices
        return createInvoice(invoice, new ArrayList<>(List.of(item)));
    }

    /** Generates the invoice for one payment-schedule stage. */
    @Transactional
    public Invoice generateStageInvoice(Long scheduleId) {
        PaymentSchedule schedule = scheduleRepository.findById(scheduleId)
                .orElseThrow(() -> new RuntimeException("Payment schedule not found: " + scheduleId));
        if (schedule.getInvoice() != null && !"CANCELLED".equals(schedule.getInvoice().getStatus())) {
            return schedule.getInvoice();
        }
        Project project = schedule.getProject();
        if (project.getCustomer() == null) {
            throw new RuntimeException("Project has no customer to invoice");
        }
        Invoice invoice = new Invoice();
        invoice.setCustomer(project.getCustomer());
        invoice.setProject(project);
        invoice.setQuotation(project.getQuotation());
        invoice.setInvoiceType("PROGRESS");
        invoice.setPaymentStage(schedule.getStage());
        invoice.setPaymentSchedule(schedule);
        invoice.setDate(LocalDate.now());
        invoice.setDueDate(schedule.getDueDate() != null ? schedule.getDueDate() : LocalDate.now().plusDays(7));
        invoice.setStatus("GENERATED");

        InvoiceItem item = new InvoiceItem();
        item.setDescription(schedule.getStage() + (schedule.getDescription() == null ? "" : " — " + schedule.getDescription()));
        item.setQuantity(1);
        item.setUnitPrice(schedule.getAmount());
        item.setGstRate(BigDecimal.valueOf(18));
        return createInvoice(invoice, new ArrayList<>(List.of(item)));
    }

    /**
     * Invoice for an "additional works" milestone added when a completed project was reworked. Its amount
     * is a difference of quote grand totals, which already include GST, so the invoice is raised with
     * "prices include GST" at the quote's own GST rate — the customer is billed exactly that difference.
     */
    @Transactional
    public Invoice generateGstInclusiveStageInvoice(Long scheduleId, BigDecimal gstRate) {
        PaymentSchedule schedule = scheduleRepository.findById(scheduleId)
                .orElseThrow(() -> new RuntimeException("Payment schedule not found: " + scheduleId));
        if (schedule.getInvoice() != null && !"CANCELLED".equals(schedule.getInvoice().getStatus())) {
            return schedule.getInvoice();
        }
        Project project = schedule.getProject();
        if (project.getCustomer() == null) {
            throw new RuntimeException("Project has no customer to invoice");
        }
        Invoice invoice = new Invoice();
        invoice.setCustomer(project.getCustomer());
        invoice.setProject(project);
        invoice.setQuotation(project.getQuotation());
        invoice.setInvoiceType("PROGRESS");
        invoice.setPaymentStage(schedule.getStage());
        invoice.setPaymentSchedule(schedule);
        invoice.setDate(LocalDate.now());
        invoice.setDueDate(schedule.getDueDate() != null ? schedule.getDueDate() : LocalDate.now().plusDays(7));
        invoice.setStatus("GENERATED");
        invoice.setTaxInclusive(true);

        InvoiceItem item = new InvoiceItem();
        item.setDescription(schedule.getDescription() != null ? schedule.getDescription() : "Additional works");
        item.setQuantity(1);
        item.setUnitPrice(schedule.getAmount());
        item.setUnitPriceIncl(schedule.getAmount());
        item.setGstRate(gstRate == null ? BigDecimal.ZERO : gstRate);
        return createInvoice(invoice, new ArrayList<>(List.of(item)));
    }

    /**
     * Re-derives amountPaid/balanceDue/status from confirmed payments and active notes.
     * The single source of truth for invoice payment state.
     */
    @Transactional
    public Invoice recalculateInvoice(Long invoiceId) {
        Invoice invoice = getInvoice(invoiceId);
        if ("CANCELLED".equals(invoice.getStatus())) return invoice;

        BigDecimal paid = BigDecimal.ZERO;
        for (CustomerPayment p : paymentRepository.findByInvoiceId(invoiceId)) {
            if ("CONFIRMED".equals(p.getStatus()) && !Boolean.TRUE.equals(p.getIsDeleted())) {
                paid = paid.add(p.getAmount());
            }
        }
        BigDecimal noteAdjustment = BigDecimal.ZERO; // credit notes reduce receivable, debit notes increase it
        for (CreditDebitNote n : noteRepository.findByInvoiceId(invoiceId)) {
            if (!"ACTIVE".equals(n.getStatus()) || Boolean.TRUE.equals(n.getIsDeleted())) continue;
            if ("CREDIT".equals(n.getType())) noteAdjustment = noteAdjustment.add(n.getAmount());
            else if ("DEBIT".equals(n.getType())) noteAdjustment = noteAdjustment.subtract(n.getAmount());
        }

        BigDecimal balance = invoice.getTotalAmount().subtract(paid).subtract(noteAdjustment);
        if (balance.signum() < 0) balance = BigDecimal.ZERO;
        invoice.setAmountPaid(paid);
        invoice.setBalanceDue(balance);

        if (!"DRAFT".equals(invoice.getStatus())) {
            if (balance.signum() == 0) {
                invoice.setStatus("PAID");
            } else if (paid.signum() > 0 || noteAdjustment.signum() > 0) {
                invoice.setStatus("PARTIAL");
            } else if (invoice.getDueDate() != null && invoice.getDueDate().isBefore(LocalDate.now())) {
                invoice.setStatus("OVERDUE");
            } else if ("PAID".equals(invoice.getStatus()) || "PARTIAL".equals(invoice.getStatus())) {
                invoice.setStatus("SENT");
            }
        }
        Invoice saved = invoiceRepository.save(invoice);
        syncScheduleFromInvoice(saved);
        return saved;
    }

    /**
     * Marks an invoice paid by recording one or more confirmed payments that settle its balance.
     * The tender can be split/combined across methods (CASH + UPI + …). A DRAFT is auto-issued
     * first. Empty splits = a single full-balance CASH payment. Status flips to PAID (or PARTIAL
     * if the tenders don't fully cover the balance) via {@link #recalculateInvoice}.
     */
    @Transactional
    public Invoice markInvoicePaid(Long invoiceId, List<InvoicePaymentSplit> splits, User user) {
        Invoice invoice = getInvoice(invoiceId);
        if ("CANCELLED".equals(invoice.getStatus())) {
            throw new RuntimeException("Cannot record payment on a cancelled invoice");
        }
        if ("DRAFT".equals(invoice.getStatus())) {
            invoice = issueInvoice(invoiceId);
        }
        BigDecimal balance = invoice.getBalanceDue() != null ? invoice.getBalanceDue() : invoice.getTotalAmount();
        if (balance == null || balance.signum() <= 0) {
            return invoice; // nothing outstanding
        }
        List<InvoicePaymentSplit> tenders = (splits == null || splits.isEmpty())
                ? List.of(new InvoicePaymentSplit("CASH", balance, null))
                : splits;

        for (InvoicePaymentSplit tender : tenders) {
            BigDecimal amount = tender.amount() != null ? tender.amount() : BigDecimal.ZERO;
            if (amount.signum() <= 0) continue;
            CustomerPayment payment = new CustomerPayment();
            payment.setCustomer(invoice.getCustomer());
            payment.setProject(invoice.getProject());
            payment.setInvoice(invoice);
            payment.setAmount(amount);
            payment.setPaymentMethod(tender.method() != null ? tender.method() : "CASH");
            payment.setPaymentType("PARTIAL");
            payment.setReferenceNumber(tender.referenceNumber());
            payment.setStatus("CONFIRMED");
            payment.setPaymentDate(LocalDate.now());
            payment.setCollectedBy(user);
            payment.setPaymentNumber(nextPaymentNumber());
            CustomerPayment saved = paymentRepository.save(payment);
            applyConfirmedPayment(saved);
        }
        return recalculateInvoice(invoiceId);
    }

    /**
     * Reverses an invoice back to unpaid: voids every confirmed payment against it (soft-delete +
     * a REVERSAL ledger entry that offsets the original receipt) and recalculates, so the invoice
     * returns to SENT/OVERDUE. Idempotent — a payment already reversed is skipped.
     */
    @Transactional
    public Invoice markInvoiceUnpaid(Long invoiceId) {
        Invoice invoice = getInvoice(invoiceId);
        if ("CANCELLED".equals(invoice.getStatus())) {
            throw new RuntimeException("Cannot change payments on a cancelled invoice");
        }
        for (CustomerPayment p : paymentRepository.findByInvoiceId(invoiceId)) {
            if (!"CONFIRMED".equals(p.getStatus()) || Boolean.TRUE.equals(p.getIsDeleted())) continue;
            if (!ledgerRepository.existsByReferenceTypeAndReferenceIdAndEntryType("PAYMENT_REVERSAL", p.getId(), "REVERSAL")) {
                postLedger(p.getCustomer(), p.getProject(), LocalDate.now(), "REVERSAL",
                        "PAYMENT_REVERSAL", p.getId(), p.getPaymentNumber(),
                        "Reversal of payment " + p.getPaymentNumber() + " (invoice " + invoice.getInvoiceNumber() + " marked unpaid)",
                        p.getAmount(), BigDecimal.ZERO);
            }
            p.setStatus("REJECTED");
            p.setIsDeleted(true);
            p.setRemarks((p.getRemarks() == null || p.getRemarks().isBlank() ? "" : p.getRemarks() + " | ")
                    + "Voided: invoice marked unpaid");
            paymentRepository.save(p);
        }
        return recalculateInvoice(invoiceId);
    }

    private void syncScheduleFromInvoice(Invoice invoice) {
        if (invoice.getPaymentSchedule() == null) return;
        scheduleRepository.findById(invoice.getPaymentSchedule().getId()).ifPresent(s -> {
            switch (invoice.getStatus()) {
                case "PAID" -> s.setStatus("PAID");
                case "PARTIAL" -> s.setStatus("PARTIAL");
                case "OVERDUE" -> s.setStatus("OVERDUE");
                default -> s.setStatus("INVOICED");
            }
            scheduleRepository.save(s);
        });
    }

    // =====================================================================
    // Payments
    // =====================================================================

    public Page<CustomerPayment> searchPayments(String status, Long customerId, Long projectId, String method,
                                                LocalDate from, LocalDate to, String search, int page, int size) {
        String q = (search == null || search.isBlank()) ? null : search.trim();
        return paymentRepository.search(emptyToNull(status), customerId, projectId, emptyToNull(method),
                from, to, q, PageRequest.of(page, size));
    }

    public List<CustomerPayment> getPaymentsForInvoice(Long invoiceId) {
        return paymentRepository.findByInvoiceId(invoiceId);
    }

    public List<CustomerPayment> getPendingApprovalPayments() {
        return paymentRepository.findByStatusAndIsDeletedFalseOrderByIdDesc("PENDING_APPROVAL");
    }

    /**
     * Records a customer payment. Confirmed payments immediately update the invoice
     * balance and post to the ledger; field collections can arrive PENDING_APPROVAL.
     */
    @Transactional
    public CustomerPayment recordPayment(CustomerPayment payment, User actingUser) {
        if (payment.getCustomer() == null || payment.getCustomer().getId() == null) {
            // derive the customer from the invoice when only the invoice is given
            if (payment.getInvoice() != null && payment.getInvoice().getId() != null) {
                payment.setCustomer(getInvoice(payment.getInvoice().getId()).getCustomer());
            } else {
                throw new RuntimeException("Payment needs a customer or an invoice");
            }
        }
        if (payment.getAmount() == null || payment.getAmount().signum() <= 0) {
            throw new RuntimeException("Payment amount must be positive");
        }
        payment.setId(null);
        payment.setPaymentNumber(nextPaymentNumber());
        if (payment.getPaymentDate() == null) payment.setPaymentDate(LocalDate.now());
        if (payment.getStatus() == null || payment.getStatus().isBlank()) payment.setStatus("CONFIRMED");
        if (payment.getCollectedBy() == null) payment.setCollectedBy(actingUser);
        if (payment.getProject() == null && payment.getInvoice() != null && payment.getInvoice().getId() != null) {
            payment.setProject(getInvoice(payment.getInvoice().getId()).getProject());
        }

        CustomerPayment saved = paymentRepository.save(payment);
        if ("CONFIRMED".equals(saved.getStatus())) {
            applyConfirmedPayment(saved);
        }
        timelineService.paymentRecorded(saved);
        return saved;
    }

    /**
     * Project conversion: link any invoices raised against the quotation (before the project existed)
     * to the new project, then record the advance the customer paid as a confirmed customer payment so
     * it shows on the project's Payments tab, ledger and outstanding. If someone raised an ADVANCE
     * invoice for the quotation, the advance settles it first (issuing it if still a draft); the rest —
     * or all of it, when there is no such invoice — is kept on account against the project.
     */
    @Transactional
    public List<CustomerPayment> recordConversionAdvance(Long quotationId, Project project, BigDecimal amount,
                                                         String method, User user) {
        return recordProjectAdvance(quotationId, project, amount, method, LocalDate.now(),
                "Advance received on project conversion", user);
    }

    /**
     * One-time backfill: moves a payment that was saved to the legacy {@code project_payments} table
     * (invisible to the Payments tab / ledger) into the finance module, with its original date. Skips —
     * and links to — a finance payment that already records the same money (same project + amount),
     * e.g. one an admin re-entered by hand. Returns the finance payment id now representing it.
     */
    @Transactional
    public Long migrateLegacyProjectPayment(Long legacyId) {
        ProjectPayment legacy = projectPaymentRepository.findById(legacyId)
                .orElseThrow(() -> new RuntimeException("Legacy project payment not found: " + legacyId));
        if (legacy.getMigratedPaymentId() != null) return legacy.getMigratedPaymentId();
        Long financeId = moveLegacyProjectPayment(legacy);
        legacy.setMigratedPaymentId(financeId != null ? financeId : 0L); // 0 = nothing to move (zero amount)
        projectPaymentRepository.save(legacy);
        return financeId;
    }

    private Long moveLegacyProjectPayment(ProjectPayment legacy) {
        Project project = legacy.getProject();
        for (CustomerPayment existing : paymentRepository.findByProjectIdAndIsDeletedFalseOrderByPaymentDateDesc(project.getId())) {
            // a payment another legacy row already claimed is not this one's duplicate (two equal instalments)
            if (!"REJECTED".equals(existing.getStatus()) && existing.getAmount() != null
                    && existing.getAmount().compareTo(legacy.getAmount()) == 0
                    && !projectPaymentRepository.existsByMigratedPaymentId(existing.getId())) {
                return existing.getId();
            }
        }
        Long quotationId = project.getQuotation() != null ? project.getQuotation().getId() : null;
        String remarks = (legacy.getRemarks() == null || legacy.getRemarks().isBlank())
                ? "Project payment" : legacy.getRemarks();
        List<CustomerPayment> recorded = recordProjectAdvance(quotationId, project, legacy.getAmount(),
                legacy.getPaymentMethod(), legacy.getPaymentDate(), remarks + " (migrated)", legacy.getReceivedBy());
        return recorded.isEmpty() ? null : recorded.get(0).getId();
    }

    private List<CustomerPayment> recordProjectAdvance(Long quotationId, Project project, BigDecimal amount,
                                                       String method, LocalDate date, String remarks, User user) {
        Invoice advanceInvoice = null;
        for (Invoice inv : quotationId == null ? List.<Invoice>of() : invoiceRepository.findByQuotationId(quotationId)) {
            if (inv.getProject() == null) {
                inv.setProject(project);
                invoiceRepository.save(inv);
            }
            if ("ADVANCE".equals(inv.getInvoiceType()) && !"CANCELLED".equals(inv.getStatus())) {
                advanceInvoice = inv;
            }
        }
        List<CustomerPayment> recorded = new ArrayList<>();
        if (amount == null || amount.signum() <= 0) return recorded;
        if (project.getCustomer() == null) {
            throw new RuntimeException("Project has no customer to record the advance against");
        }
        String tender = normalizePaymentMethod(method);
        BigDecimal remaining = amount;

        if (advanceInvoice != null) {
            if ("DRAFT".equals(advanceInvoice.getStatus())) advanceInvoice = issueInvoice(advanceInvoice.getId());
            BigDecimal balance = advanceInvoice.getBalanceDue() != null ? advanceInvoice.getBalanceDue()
                    : advanceInvoice.getTotalAmount();
            if (balance != null && balance.signum() > 0) {
                BigDecimal applied = remaining.min(balance);
                recorded.add(recordPayment(conversionPayment(project, advanceInvoice, applied, tender, date, remarks), user));
                remaining = remaining.subtract(applied);
            }
        }
        if (remaining.signum() > 0) {
            recorded.add(recordPayment(conversionPayment(project, null, remaining, tender, date, remarks), user));
        }
        return recorded;
    }

    private CustomerPayment conversionPayment(Project project, Invoice invoice, BigDecimal amount, String method,
                                              LocalDate date, String remarks) {
        CustomerPayment p = new CustomerPayment();
        p.setCustomer(project.getCustomer());
        p.setProject(project);
        p.setInvoice(invoice);
        p.setAmount(amount);
        p.setPaymentMethod(method);
        p.setPaymentType("ADVANCE");
        p.setStatus("CONFIRMED");
        p.setPaymentDate(date != null ? date : LocalDate.now());
        p.setRemarks(remarks);
        return p;
    }

    /** Maps the friendly labels used on conversion screens ("Bank Transfer", "Card") to payment codes. */
    private static String normalizePaymentMethod(String method) {
        if (method == null || method.isBlank()) return "CASH";
        return method.trim().toUpperCase().replace(' ', '_');
    }

    @Transactional
    public CustomerPayment approvePayment(Long id) {
        CustomerPayment payment = paymentRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Payment not found: " + id));
        if (!"PENDING_APPROVAL".equals(payment.getStatus())) return payment;
        payment.setStatus("CONFIRMED");
        CustomerPayment saved = paymentRepository.save(payment);
        applyConfirmedPayment(saved);
        timelineService.paymentApproved(saved);
        return saved;
    }

    @Transactional
    public CustomerPayment rejectPayment(Long id, String reason) {
        CustomerPayment payment = paymentRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Payment not found: " + id));
        if (!"PENDING_APPROVAL".equals(payment.getStatus())) {
            throw new RuntimeException("Only pending payments can be rejected");
        }
        payment.setStatus("REJECTED");
        payment.setRemarks((payment.getRemarks() == null ? "" : payment.getRemarks() + " | ") + "Rejected: " + reason);
        CustomerPayment rejected = paymentRepository.save(payment);
        timelineService.paymentRejected(rejected, reason);
        return rejected;
    }

    /**
     * Edits a recorded payment (amount, method, date, reference, remarks, collector). The ledger is
     * append-only, so a changed amount on a confirmed payment posts an adjustment entry for the
     * difference and the invoice is recalculated.
     */
    @Transactional
    public CustomerPayment updatePayment(Long id, CustomerPayment in, User user) {
        CustomerPayment p = paymentRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Payment not found: " + id));
        if (Boolean.TRUE.equals(p.getIsDeleted())) throw new RuntimeException("A deleted payment can't be edited");
        if ("REJECTED".equals(p.getStatus())) throw new RuntimeException("A rejected payment can't be edited");
        if (in.getAmount() == null || in.getAmount().signum() <= 0) {
            throw new RuntimeException("Payment amount must be positive");
        }
        java.math.BigDecimal old = p.getAmount();
        java.math.BigDecimal delta = in.getAmount().subtract(old);
        p.setAmount(in.getAmount());
        if (in.getPaymentMethod() != null && !in.getPaymentMethod().isBlank()) p.setPaymentMethod(in.getPaymentMethod());
        if (in.getPaymentDate() != null) p.setPaymentDate(in.getPaymentDate());
        p.setReferenceNumber(in.getReferenceNumber() == null || in.getReferenceNumber().isBlank() ? null : in.getReferenceNumber().trim());
        p.setRemarks(in.getRemarks());
        if (in.getCollectedBy() != null && in.getCollectedBy().getId() != null) p.setCollectedBy(in.getCollectedBy());
        // Attach an already-recorded, not-yet-invoiced payment to an invoice (no new money is created).
        if (p.getInvoice() == null && in.getInvoice() != null && in.getInvoice().getId() != null) {
            Invoice target = getInvoice(in.getInvoice().getId());
            if ("CANCELLED".equals(target.getStatus())) throw new RuntimeException("Cannot link a payment to a cancelled invoice");
            if (p.getCustomer() != null && target.getCustomer() != null
                    && !p.getCustomer().getId().equals(target.getCustomer().getId())) {
                throw new RuntimeException("This payment belongs to a different customer");
            }
            p.setInvoice(target);
        }
        CustomerPayment saved = paymentRepository.save(p);
        if ("CONFIRMED".equals(saved.getStatus()) && delta.signum() != 0) {
            String why = "Payment " + saved.getPaymentNumber() + " edited by " + (user != null ? user.getEmail() : "system")
                    + " (" + old + " → " + in.getAmount() + ")";
            if (delta.signum() > 0) {
                postLedger(saved.getCustomer(), saved.getProject(), LocalDate.now(), "PAYMENT", "PAYMENT_EDIT",
                        saved.getId(), saved.getPaymentNumber(), why, BigDecimal.ZERO, delta);
            } else {
                postLedger(saved.getCustomer(), saved.getProject(), LocalDate.now(), "REVERSAL", "PAYMENT_EDIT",
                        saved.getId(), saved.getPaymentNumber(), why, delta.negate(), BigDecimal.ZERO);
            }
        }
        if (saved.getInvoice() != null && saved.getInvoice().getId() != null) recalculateInvoice(saved.getInvoice().getId());
        timelineService.paymentEdited(saved, old);
        return saved;
    }

    /** Deletes a recorded payment (soft delete with a remark). A confirmed one is reversed in the ledger and the invoice recalculated. */
    @Transactional
    public CustomerPayment deletePayment(Long id, String reason, User user) {
        if (reason == null || reason.isBlank()) throw new RuntimeException("Please give a remark for deleting this payment.");
        CustomerPayment p = paymentRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Payment not found: " + id));
        if (Boolean.TRUE.equals(p.getIsDeleted())) throw new RuntimeException("Payment is already deleted");
        if ("CONFIRMED".equals(p.getStatus())
                && !ledgerRepository.existsByReferenceTypeAndReferenceIdAndEntryType("PAYMENT_REVERSAL", p.getId(), "REVERSAL")) {
            postLedger(p.getCustomer(), p.getProject(), LocalDate.now(), "REVERSAL", "PAYMENT_REVERSAL", p.getId(),
                    p.getPaymentNumber(), "Reversal of payment " + p.getPaymentNumber() + " (deleted: " + reason.trim() + ")",
                    p.getAmount(), BigDecimal.ZERO);
        }
        p.setDeleteReason(reason.trim());
        p.setIsDeleted(true);
        p.setDeletedAt(java.time.LocalDateTime.now());
        p.setDeletedBy(user != null ? user.getEmail() : "system");
        CustomerPayment saved = paymentRepository.save(p);
        if (saved.getInvoice() != null && saved.getInvoice().getId() != null) recalculateInvoice(saved.getInvoice().getId());
        timelineService.paymentDeleted(saved, reason);
        return saved;
    }

    private void applyConfirmedPayment(CustomerPayment payment) {
        if (!ledgerRepository.existsByReferenceTypeAndReferenceIdAndEntryType("PAYMENT", payment.getId(), "PAYMENT")) {
            postLedger(payment.getCustomer(), payment.getProject(), payment.getPaymentDate(), "PAYMENT",
                    "PAYMENT", payment.getId(), payment.getPaymentNumber(),
                    "Payment received" + (payment.getPaymentMethod() == null ? "" : " via " + payment.getPaymentMethod()),
                    BigDecimal.ZERO, payment.getAmount());
        }
        if (payment.getInvoice() != null && payment.getInvoice().getId() != null) {
            recalculateInvoice(payment.getInvoice().getId());
        }
        notifyFinanceUsers("Payment " + payment.getPaymentNumber() + " received",
                "₹" + payment.getAmount() + " from " + payment.getCustomer().getName(),
                "PAYMENT_RECEIVED", "/finance/payments");
    }

    // =====================================================================
    // Credit / Debit notes
    // =====================================================================

    public Page<CreditDebitNote> getNotes(int page, int size) {
        return noteRepository.findAllByOrderByDateDesc(PageRequest.of(page, size));
    }

    @Transactional
    public CreditDebitNote addNote(CreditDebitNote note) {
        if (note.getCustomer() == null || note.getCustomer().getId() == null) {
            throw new RuntimeException("Note needs a customer");
        }
        if (!"CREDIT".equals(note.getType()) && !"DEBIT".equals(note.getType())) {
            throw new RuntimeException("Note type must be CREDIT or DEBIT");
        }
        note.setId(null);
        if (note.getDate() == null) note.setDate(LocalDate.now());
        note.setStatus("ACTIVE");
        if (note.getNoteNumber() == null || note.getNoteNumber().isBlank()) {
            note.setNoteNumber(nextNoteNumber(note.getType()));
        }
        CreditDebitNote saved = noteRepository.save(note);
        boolean isCredit = "CREDIT".equals(saved.getType());
        postLedger(saved.getCustomer(), saved.getProject(), saved.getDate(),
                isCredit ? "CREDIT_NOTE" : "DEBIT_NOTE", "NOTE", saved.getId(), saved.getNoteNumber(),
                (saved.getReason() == null ? (isCredit ? "Credit note" : "Debit note") : saved.getReason()),
                isCredit ? BigDecimal.ZERO : saved.getAmount(),
                isCredit ? saved.getAmount() : BigDecimal.ZERO);
        if (saved.getInvoice() != null && saved.getInvoice().getId() != null) {
            recalculateInvoice(saved.getInvoice().getId());
        }
        return saved;
    }

    @Transactional
    public CreditDebitNote cancelNote(Long id) {
        CreditDebitNote note = noteRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Note not found: " + id));
        if (!"ACTIVE".equals(note.getStatus())) return note;
        note.setStatus("CANCELLED");
        CreditDebitNote saved = noteRepository.save(note);
        boolean isCredit = "CREDIT".equals(saved.getType());
        if (!ledgerRepository.existsByReferenceTypeAndReferenceIdAndEntryType("NOTE", id, "REVERSAL")) {
            postLedger(saved.getCustomer(), saved.getProject(), LocalDate.now(), "REVERSAL", "NOTE", id,
                    saved.getNoteNumber(), "Note " + saved.getNoteNumber() + " cancelled",
                    isCredit ? saved.getAmount() : BigDecimal.ZERO,
                    isCredit ? BigDecimal.ZERO : saved.getAmount());
        }
        if (saved.getInvoice() != null && saved.getInvoice().getId() != null) {
            recalculateInvoice(saved.getInvoice().getId());
        }
        return saved;
    }

    // =====================================================================
    // Refunds
    // =====================================================================

    public Page<Refund> getRefunds(int page, int size) {
        return refundRepository.findByIsDeletedFalseOrderByIdDesc(PageRequest.of(page, size));
    }

    @Transactional
    public Refund requestRefund(Refund refund, User actingUser) {
        if (refund.getCustomer() == null || refund.getCustomer().getId() == null) {
            throw new RuntimeException("Refund needs a customer");
        }
        if (refund.getAmount() == null || refund.getAmount().signum() <= 0) {
            throw new RuntimeException("Refund amount must be positive");
        }
        refund.setId(null);
        refund.setStatus("PENDING");
        refund.setRequestedBy(actingUser);
        refund.setRefundNumber(nextRefundNumber());
        return refundRepository.save(refund);
    }

    @Transactional
    public Refund decideRefund(Long id, boolean approve, User actingUser) {
        Refund refund = refundRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Refund not found: " + id));
        if (!"PENDING".equals(refund.getStatus())) {
            throw new RuntimeException("Refund already decided");
        }
        refund.setStatus(approve ? "APPROVED" : "REJECTED");
        refund.setApprovedBy(actingUser);
        refund.setDecidedAt(LocalDateTime.now());
        Refund saved = refundRepository.save(refund);
        if (approve) {
            notifyFinanceUsers("Refund " + saved.getRefundNumber() + " approved",
                    "₹" + saved.getAmount() + " to " + saved.getCustomer().getName(),
                    "REFUND_APPROVED", "/finance/payments");
        }
        return saved;
    }

    @Transactional
    public Refund markRefundPaid(Long id, String paymentMethod, String referenceNumber) {
        Refund refund = refundRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Refund not found: " + id));
        if (!"APPROVED".equals(refund.getStatus())) {
            throw new RuntimeException("Refund must be approved before payout");
        }
        refund.setStatus("PAID");
        refund.setRefundDate(LocalDate.now());
        refund.setPaymentMethod(paymentMethod);
        refund.setReferenceNumber(referenceNumber);
        Refund saved = refundRepository.save(refund);
        if (!ledgerRepository.existsByReferenceTypeAndReferenceIdAndEntryType("REFUND", id, "REFUND")) {
            postLedger(saved.getCustomer(), saved.getProject(), saved.getRefundDate(), "REFUND", "REFUND", id,
                    saved.getRefundNumber(), "Refund paid" + (saved.getReason() == null ? "" : ": " + saved.getReason()),
                    saved.getAmount(), BigDecimal.ZERO);
        }
        return saved;
    }

    // =====================================================================
    // Payment schedules
    // =====================================================================

    public List<PaymentSchedule> getSchedulesForProject(Long projectId) {
        return scheduleRepository.findByProjectIdAndIsDeletedFalseOrderBySortOrderAscIdAsc(projectId);
    }

    @Transactional
    public PaymentSchedule saveSchedule(PaymentSchedule schedule) {
        if (schedule.getProject() == null || schedule.getProject().getId() == null) {
            throw new RuntimeException("Schedule needs a project");
        }
        return scheduleRepository.save(schedule);
    }

    @Transactional
    public void deleteSchedule(Long id) {
        scheduleRepository.findById(id).ifPresent(s -> {
            if (s.getInvoice() != null) {
                throw new RuntimeException("Stage already invoiced; cancel the invoice first");
            }
            s.setIsDeleted(true);
            s.setDeletedAt(LocalDateTime.now());
            scheduleRepository.save(s);
        });
    }

    /** Seeds the standard 8-stage plan proportioned over the project's quotation value (or budget). */
    @Transactional
    public List<PaymentSchedule> generateDefaultSchedule(Long projectId) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new RuntimeException("Project not found: " + projectId));
        List<PaymentSchedule> existing = getSchedulesForProject(projectId);
        if (!existing.isEmpty()) return existing;

        BigDecimal base = project.getQuotation() != null && project.getQuotation().getGrandTotal() != null
                ? project.getQuotation().getGrandTotal()
                : project.getBudget();
        if (base == null || base.signum() <= 0) {
            throw new RuntimeException("Project has no quotation value or budget to build a schedule from");
        }
        // {stage, value-share %, work-progress trigger % (null = not progress-driven)}
        String[][] stages = {
                {"QUOTATION_ADVANCE", "20", null}, {"DESIGN_APPROVAL", "10", null}, {"MATERIAL_PURCHASE", "25", null},
                {"WORK_STARTED", "15", "5"}, {"COMPLETION_50", "10", "50"}, {"COMPLETION_75", "10", "75"},
                {"PROJECT_COMPLETION", "8", "90"}, {"FINAL_SETTLEMENT", "2", "100"}
        };
        List<PaymentSchedule> created = new ArrayList<>();
        int order = 0;
        for (String[] s : stages) {
            PaymentSchedule ps = new PaymentSchedule();
            ps.setProject(project);
            ps.setStage(s[0]);
            ps.setPercentage(new BigDecimal(s[1]));
            ps.setTriggerPercentage(s[2] == null ? null : new BigDecimal(s[2]));
            ps.setAmount(base.multiply(new BigDecimal(s[1])).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
            ps.setSortOrder(order++);
            created.add(scheduleRepository.save(ps));
        }
        return created;
    }

    /**
     * Combined completion tracker for a project: work progress %, payment collected %, and each
     * payment milestone with its work-progress trigger, whether work has reached it, and its
     * invoice/paid state. Powers the "Completion & Billing" panel.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getBillingProgress(Long projectId) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new RuntimeException("Project not found: " + projectId));
        int workPercent = project.getProgress() == null ? 0 : project.getProgress();
        List<PaymentSchedule> schedules = getSchedulesForProject(projectId);

        BigDecimal scheduledTotal = BigDecimal.ZERO;
        BigDecimal invoicedTotal = BigDecimal.ZERO;   // scheduled amount of stages already billed
        BigDecimal collectedTotal = BigDecimal.ZERO;  // in ex-GST schedule terms (partials pro-rated)
        List<Map<String, Object>> stages = new ArrayList<>();

        for (PaymentSchedule s : schedules) {
            BigDecimal amount = s.getAmount() == null ? BigDecimal.ZERO : s.getAmount();
            scheduledTotal = scheduledTotal.add(amount);
            String status = s.getStatus();
            boolean billed = !"PENDING".equalsIgnoreCase(status);
            if (billed) invoicedTotal = invoicedTotal.add(amount);

            BigDecimal collectedForStage = BigDecimal.ZERO;
            if ("PAID".equalsIgnoreCase(status)) {
                collectedForStage = amount;
            } else if ("PARTIAL".equalsIgnoreCase(status) && s.getInvoice() != null
                    && s.getInvoice().getTotalAmount() != null && s.getInvoice().getTotalAmount().signum() > 0) {
                BigDecimal ratio = (s.getInvoice().getAmountPaid() == null ? BigDecimal.ZERO : s.getInvoice().getAmountPaid())
                        .divide(s.getInvoice().getTotalAmount(), 6, RoundingMode.HALF_UP);
                collectedForStage = amount.multiply(ratio).setScale(2, RoundingMode.HALF_UP);
            }
            collectedTotal = collectedTotal.add(collectedForStage);

            boolean reached = s.getTriggerPercentage() != null
                    && BigDecimal.valueOf(workPercent).compareTo(s.getTriggerPercentage()) >= 0;

            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("id", s.getId());
            row.put("stage", s.getStage());
            row.put("description", s.getDescription());
            row.put("percentage", s.getPercentage());
            row.put("triggerPercentage", s.getTriggerPercentage());
            row.put("amount", amount);
            row.put("status", status);
            row.put("autoTriggered", s.isAutoTriggered());
            row.put("reached", reached);
            row.put("progressDriven", s.getTriggerPercentage() != null);
            if (s.getInvoice() != null) {
                Map<String, Object> inv = new java.util.LinkedHashMap<>();
                inv.put("id", s.getInvoice().getId());
                inv.put("invoiceNumber", s.getInvoice().getInvoiceNumber());
                inv.put("status", s.getInvoice().getStatus());
                inv.put("totalAmount", s.getInvoice().getTotalAmount());
                inv.put("amountPaid", s.getInvoice().getAmountPaid());
                inv.put("balanceDue", s.getInvoice().getBalanceDue());
                row.put("invoice", inv);
            }
            stages.add(row);
        }

        int paymentPercent = scheduledTotal.signum() == 0 ? 0
                : collectedTotal.multiply(BigDecimal.valueOf(100))
                        .divide(scheduledTotal, 0, RoundingMode.HALF_UP).intValue();
        if (paymentPercent > 100) paymentPercent = 100;

        boolean allPaid = !schedules.isEmpty() && schedules.stream().allMatch(s -> "PAID".equalsIgnoreCase(s.getStatus()));

        Map<String, Object> d = new java.util.LinkedHashMap<>();
        d.put("projectId", project.getId());
        d.put("projectName", project.getProjectName());
        d.put("projectStatus", project.getStatus());
        d.put("workPercent", workPercent);
        d.put("paymentPercent", paymentPercent);
        d.put("scheduledTotal", scheduledTotal);
        d.put("invoicedTotal", invoicedTotal);
        d.put("collectedTotal", collectedTotal);
        d.put("hasSchedule", !schedules.isEmpty());
        d.put("fullySettled", workPercent >= 100 && allPaid);
        d.put("stages", stages);
        return d;
    }

    // =====================================================================
    // Ledger & outstanding
    // =====================================================================

    private void postLedger(Customer customer, Project project, LocalDate date, String entryType,
                            String referenceType, Long referenceId, String referenceNumber,
                            String description, BigDecimal debit, BigDecimal credit) {
        CustomerLedgerEntry entry = new CustomerLedgerEntry();
        entry.setCustomer(customer);
        entry.setProject(project);
        entry.setEntryDate(date != null ? date : LocalDate.now());
        entry.setEntryType(entryType);
        entry.setReferenceType(referenceType);
        entry.setReferenceId(referenceId);
        entry.setReferenceNumber(referenceNumber);
        entry.setDescription(description);
        entry.setDebit(debit);
        entry.setCredit(credit);
        ledgerRepository.save(entry);
    }

    private void postInvoiceToLedger(Invoice invoice) {
        if (ledgerRepository.existsByReferenceTypeAndReferenceIdAndEntryType("INVOICE", invoice.getId(), "INVOICE")) {
            return;
        }
        postLedger(invoice.getCustomer(), invoice.getProject(), invoice.getDate(), "INVOICE", "INVOICE",
                invoice.getId(), invoice.getInvoiceNumber(),
                invoice.getInvoiceType() + " invoice " + invoice.getInvoiceNumber(),
                invoice.getTotalAmount(), BigDecimal.ZERO);
    }

    /** Full statement: opening balance, dated entries with running balance, closing balance. */
    public Map<String, Object> getCustomerLedger(Long customerId, LocalDate from, LocalDate to) {
        Customer customer = customerRepository.findById(customerId)
                .orElseThrow(() -> new RuntimeException("Customer not found: " + customerId));
        BigDecimal opening = customer.getOpeningBalance() == null ? BigDecimal.ZERO : customer.getOpeningBalance();

        List<CustomerLedgerEntry> entries;
        if (from != null) {
            opening = opening.add(ledgerRepository.netBalanceBefore(customerId, from));
            entries = ledgerRepository.findByCustomerIdAndEntryDateBetweenAndIsDeletedFalseOrderByEntryDateAscIdAsc(
                    customerId, from, to != null ? to : LocalDate.now().plusYears(100));
        } else {
            entries = ledgerRepository.findByCustomerIdAndIsDeletedFalseOrderByEntryDateAscIdAsc(customerId);
            if (to != null) {
                entries = entries.stream().filter(e -> !e.getEntryDate().isAfter(to)).toList();
            }
        }

        BigDecimal running = opening;
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal totalDebit = BigDecimal.ZERO, totalCredit = BigDecimal.ZERO;
        for (CustomerLedgerEntry e : entries) {
            running = running.add(e.getDebit()).subtract(e.getCredit());
            totalDebit = totalDebit.add(e.getDebit());
            totalCredit = totalCredit.add(e.getCredit());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", e.getId());
            row.put("date", e.getEntryDate());
            row.put("type", e.getEntryType());
            row.put("referenceType", e.getReferenceType());
            row.put("referenceId", e.getReferenceId());
            row.put("referenceNumber", e.getReferenceNumber());
            row.put("description", e.getDescription());
            row.put("debit", e.getDebit());
            row.put("credit", e.getCredit());
            row.put("balance", running);
            rows.add(row);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("customerId", customerId);
        result.put("customerName", customer.getName());
        result.put("openingBalance", opening);
        result.put("entries", rows);
        result.put("totalDebit", totalDebit);
        result.put("totalCredit", totalCredit);
        result.put("closingBalance", running);
        return result;
    }

    /** Outstanding position for one customer: total due, overdue, upcoming, last payment. */
    public Map<String, Object> getCustomerOutstanding(Long customerId) {
        Customer customer = customerRepository.findById(customerId)
                .orElseThrow(() -> new RuntimeException("Customer not found: " + customerId));
        BigDecimal opening = customer.getOpeningBalance() == null ? BigDecimal.ZERO : customer.getOpeningBalance();
        BigDecimal outstanding = opening.add(ledgerRepository.netBalance(customerId));

        LocalDate today = LocalDate.now();
        BigDecimal overdue = BigDecimal.ZERO, upcoming = BigDecimal.ZERO;
        for (Invoice i : invoiceRepository.findByCustomerId(customerId)) {
            if (Boolean.TRUE.equals(i.getIsDeleted()) || !OPEN_INVOICE_STATUSES.contains(i.getStatus())) continue;
            BigDecimal due = i.getBalanceDue() == null ? BigDecimal.ZERO : i.getBalanceDue();
            if (i.getDueDate() != null && i.getDueDate().isBefore(today)) overdue = overdue.add(due);
            else upcoming = upcoming.add(due);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("customerId", customerId);
        result.put("customerName", customer.getName());
        result.put("totalOutstanding", outstanding);
        result.put("overdueAmount", overdue);
        result.put("upcomingDue", upcoming);
        result.put("lastPaymentDate", paymentRepository.lastPaymentDateForCustomer(customerId));
        result.put("creditLimit", customer.getCreditLimit());
        result.put("openingBalance", opening);
        return result;
    }

    /** Outstanding list across customers with anything open (for the outstanding screen). */
    public List<Map<String, Object>> getAllOutstanding() {
        Map<Long, Map<String, Object>> byCustomer = new LinkedHashMap<>();
        LocalDate today = LocalDate.now();
        for (Invoice i : invoiceRepository.findByStatusInAndIsDeletedFalse(OPEN_INVOICE_STATUSES)) {
            Customer c = i.getCustomer();
            Map<String, Object> row = byCustomer.computeIfAbsent(c.getId(), k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("customerId", c.getId());
                m.put("customerName", c.getName());
                m.put("phone", c.getPhone());
                m.put("totalOutstanding", BigDecimal.ZERO);
                m.put("overdueAmount", BigDecimal.ZERO);
                m.put("openInvoices", 0);
                m.put("creditLimit", c.getCreditLimit());
                m.put("lastPaymentDate", paymentRepository.lastPaymentDateForCustomer(c.getId()));
                return m;
            });
            BigDecimal due = i.getBalanceDue() == null ? BigDecimal.ZERO : i.getBalanceDue();
            row.put("totalOutstanding", ((BigDecimal) row.get("totalOutstanding")).add(due));
            if (i.getDueDate() != null && i.getDueDate().isBefore(today)) {
                row.put("overdueAmount", ((BigDecimal) row.get("overdueAmount")).add(due));
            }
            row.put("openInvoices", ((Integer) row.get("openInvoices")) + 1);
        }
        return new ArrayList<>(byCustomer.values());
    }

    // =====================================================================
    // Helpers
    // =====================================================================

    private String emptyToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }

    void notifyFinanceUsers(String title, String message, String type, String actionUrl) {
        notifyFinanceUsers(title, message, type, actionUrl, false);
    }

    /** Deduped variant for the daily reminder sweep — skips a recipient who already has this unread. */
    void notifyFinanceUsersDeduped(String title, String message, String type, String actionUrl) {
        notifyFinanceUsers(title, message, type, actionUrl, true);
    }

    private void notifyFinanceUsers(String title, String message, String type, String actionUrl, boolean deduped) {
        try {
            List<User> recipients = userRepository.findByRoleNames(
                    List.of("ROLE_ADMIN"));
            for (User u : recipients) {
                if (deduped) {
                    notificationService.dispatchIfAbsent(title, message, type, u.getId(), actionUrl);
                } else {
                    notificationService.dispatch(title, message, type, u.getId(), actionUrl);
                }
            }
        } catch (Exception ignored) {
            // notifications must never break a financial transaction
        }
    }
}
