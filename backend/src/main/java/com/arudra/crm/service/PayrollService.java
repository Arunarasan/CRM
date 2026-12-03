package com.arudra.crm.service;

import com.arudra.crm.dto.payroll.PayrollLine;
import com.arudra.crm.entity.*;
import com.arudra.crm.exception.ResourceNotFoundException;
import com.arudra.crm.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.*;

/**
 * Employee payroll engine: hours-based payslip generation (HOURLY or MONTHLY priced from the same
 * attendance hours, with bonus/deduction/advance/loan recovery), advances, loans, payslips, register,
 * dashboard and reports.
 *
 * <p>Contractor money is deliberately NOT computed here — the finance dashboard's contractor half only
 * reads the existing contractor bill/payment repositories. Employees and contractors share the master
 * record ({@link Workforce}) but keep separate financial workflows, per the module's design.
 */
@Service
public class PayrollService {

    /** Fallback paid working days/month when an employee has none set (see Employee.workingDaysPerMonth). */
    private static final int STANDARD_WORKING_DAYS = 26;
    private static final List<String> ACTIVE_ADVANCE_STATES = List.of("APPROVED", "RECOVERING");
    private static final ThreadLocal<Boolean> PREVIEWING = new ThreadLocal<>();

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private SalaryRecordRepository salaryRepository;
    @Autowired private NotificationService notificationService;
    @Autowired private com.arudra.crm.repository.UserRepository userRepository;
    @Autowired private EmployeeAdvanceRepository advanceRepository;
    @Autowired private EmployeeLoanRepository loanRepository;
    @Autowired private PayrollRecoveryRepository recoveryRepository;
    @Autowired private AttendanceRepository attendanceRepository;
    @Autowired private ContractorBillRepository billRepository;
    @Autowired private ContractorPaymentRepository paymentRepository;
    @Autowired private ContractorWorkPackageRepository workPackageRepository;
    @Autowired private EmployeeBonusRepository bonusRepository;
    @Autowired private ProjectRepository projectRepository;
    @Autowired private EmployeeDeductionRepository deductionRepository;
    @Autowired private com.arudra.crm.repository.PayrollRequestRepository payrollRequestRepository;
    @Autowired private EmployeeTimeService timeService;
    @Autowired private PayslipLineItemRepository lineItemRepository;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired private EmployeeReviewRepository employeeReviewRepository;
    @Autowired private LeadRepository leadRepository;
    @Autowired private SiteSettingRepository siteSettingRepository;
    @Autowired private HrService hrService;
    @Autowired private PayslipSettingsService payslipSettings;
    @Autowired private EmployeeCelebrationService celebrations;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired private com.arudra.crm.repository.TaskAssignmentRepository taskAssignmentRepository;
    @Autowired private com.arudra.crm.repository.TaskRepository taskRepository;
    @Autowired private com.arudra.crm.repository.LeadDocumentRepository leadDocumentRepository;
    @Autowired private com.arudra.crm.repository.TaskTimeLogRepository taskTimeLogRepository;

    // ============================================================ advances & loans
    @Transactional
    public EmployeeAdvance createAdvance(Long employeeId, EmployeeAdvance payload) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found: " + employeeId));
        payload.setId(null);
        payload.setEmployee(employee);
        payload.setStatus("PENDING");
        payload.setRecoveredAmount(BigDecimal.ZERO);
        payload.setBalance(nz(payload.getAmount()));
        if (payload.getAdvanceDate() == null) payload.setAdvanceDate(LocalDate.now());
        return advanceRepository.save(payload);
    }

    @Transactional
    public EmployeeAdvance approveAdvance(Long id, User approver) {
        EmployeeAdvance a = advanceRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Advance not found: " + id));
        a.setStatus("APPROVED");
        a.setApprovedBy(approver);
        if (a.getBalance() == null || a.getBalance().signum() == 0) a.setBalance(nz(a.getAmount()));
        return advanceRepository.save(a);
    }

    public List<EmployeeAdvance> advancesForEmployee(Long employeeId) {
        return advanceRepository.findByEmployeeIdOrderByIdDesc(employeeId);
    }

    @Transactional
    public EmployeeLoan createLoan(Long employeeId, EmployeeLoan payload) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found: " + employeeId));
        payload.setId(null);
        payload.setEmployee(employee);
        payload.setStatus("ACTIVE");
        payload.setRecoveredAmount(BigDecimal.ZERO);
        payload.setBalance(nz(payload.getPrincipal()));
        if (payload.getDisbursedDate() == null) payload.setDisbursedDate(LocalDate.now());
        return loanRepository.save(payload);
    }

    @Transactional
    public EmployeeLoan closeLoan(Long id) {
        EmployeeLoan l = loanRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Loan not found: " + id));
        l.setStatus("CLOSED");
        return loanRepository.save(l);
    }

    /**
     * Before an advance / loan is deleted (wrong data): take back what unpaid payslips deducted for it and
     * re-total them. Refused only if a recovery already sits on a PAID payslip — that money has left.
     */
    private void undoRecoveriesFor(String sourceType, Long sourceId) {
        List<PayrollRecovery> recoveries = recoveryRepository.findBySourceTypeAndSourceId(sourceType, sourceId);
        for (PayrollRecovery pr : recoveries) {
            if ("PAID".equalsIgnoreCase(pr.getSalaryRecord().getStatus())) {
                throw new IllegalStateException("Part of this was already deducted on a payslip that is paid, so it can't be deleted. "
                        + "Close it instead, or add a manual correction.");
            }
        }
        for (PayrollRecovery pr : recoveries) {
            SalaryRecord rec = pr.getSalaryRecord();
            BigDecimal amt = nz(pr.getAmount());
            if ("ADVANCE".equals(sourceType)) rec.setAdvanceRecovery(nz(rec.getAdvanceRecovery()).subtract(amt).max(BigDecimal.ZERO));
            else rec.setLoanRecovery(nz(rec.getLoanRecovery()).subtract(amt).max(BigDecimal.ZERO));
            PayslipEditService.applyTotals(rec, lineItemRepository.findBySalaryRecordId(rec.getId()));
            salaryRepository.save(rec);
        }
        recoveryRepository.deleteAll(recoveries);
        recoveryRepository.flush();
    }

    /** Admin delete of a lent advance; deductions already on unpaid payslips are taken back. */
    @Transactional
    public void deleteAdvance(Long id) {
        EmployeeAdvance a = advanceRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Advance not found: " + id));
        undoRecoveriesFor("ADVANCE", id);
        advanceRepository.delete(a);
    }

    /** Admin delete of a loan; EMIs already on unpaid payslips are taken back. */
    @Transactional
    public void deleteLoan(Long id) {
        EmployeeLoan l = loanRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Loan not found: " + id));
        undoRecoveriesFor("LOAN", id);
        loanRepository.delete(l);
    }

    /**
     * Admin delete of a borrow / repay request. Refused if it was already taken into a payslip; a borrow
     * request that became an advance removes that advance too (only while nothing has been recovered).
     */
    @Transactional
    public void deletePayrollRequest(Long id) {
        com.arudra.crm.entity.PayrollRequest r = payrollRequestRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Payroll request not found: " + id));
        if (r.getAppliedSalaryRecordId() != null) {
            throw new IllegalStateException("This request is already on a payslip, so it can't be deleted.");
        }
        if (r.getConvertedAdvanceId() != null) {
            advanceRepository.findById(r.getConvertedAdvanceId()).ifPresent(a -> {
                undoRecoveriesFor("ADVANCE", a.getId());
                advanceRepository.delete(a);
            });
        }
        r.setIsDeleted(true);
        payrollRequestRepository.save(r);
    }

    public List<EmployeeLoan> loansForEmployee(Long employeeId) {
        return loanRepository.findByEmployeeIdOrderByIdDesc(employeeId);
    }

    // ================================================ employee payroll requests
    /**
     * Saves an employee-raised money request (advance / one-off loan repayment / other) as PENDING and
     * notifies admins. The caller (portal) has already resolved and set the employee + requestedBy and
     * validated ownership of any referenced loan.
     */
    @Transactional
    public com.arudra.crm.entity.PayrollRequest createPayrollRequest(com.arudra.crm.entity.PayrollRequest payload) {
        if (payload.getEmployee() == null) throw new IllegalArgumentException("Employee is required.");
        if (payload.getAmount() == null || payload.getAmount().signum() <= 0) {
            throw new IllegalArgumentException("Amount must be greater than zero.");
        }
        String type = payload.getRequestType();
        if (type == null) throw new IllegalArgumentException("Request type is required.");
        payload.setId(null);
        payload.setStatus("PENDING");
        payload.setApprovedBy(null);
        payload.setDecidedAt(null);
        payload.setAppliedSalaryRecordId(null);
        payload.setConvertedAdvanceId(null);
        if (!"CREDIT".equalsIgnoreCase(payload.getDirection())) payload.setDirection("DEBIT");
        com.arudra.crm.entity.PayrollRequest saved = payrollRequestRepository.save(payload);
        // Link straight to this employee's profile → Payroll tab, where the request shows in the
        // Advances / Loans cards and can be approved.
        String link = "/hr/employees/" + payload.getEmployee().getId() + "?tab=payroll";
        notificationService.dispatchToAdmins("Payroll Request",
                (payload.getEmployee().getFirstName() != null ? payload.getEmployee().getFirstName() : "An employee")
                        + " raised a " + prettyRequestType(type) + " request of " + saved.getAmount(),
                "PAYROLL", link,
                saved.getRequestedBy() != null ? saved.getRequestedBy().getId() : null);
        return saved;
    }

    public List<com.arudra.crm.entity.PayrollRequest> payrollRequestsForEmployee(Long employeeId) {
        return payrollRequestRepository.findByEmployeeIdAndIsDeletedFalseOrderByIdDesc(employeeId);
    }

    public List<com.arudra.crm.entity.PayrollRequest> allPayrollRequests(String status) {
        return (status == null || status.isBlank())
                ? payrollRequestRepository.findByIsDeletedFalseOrderByIdDesc()
                : payrollRequestRepository.findByStatusAndIsDeletedFalseOrderByIdDesc(status);
    }

    /**
     * Approve a pending request. An ADVANCE spawns an APPROVED {@link EmployeeAdvance} (so the existing
     * multi-month recovery engine takes over) and the request becomes CONVERTED. A LOAN_REPAYMENT / OTHER
     * simply becomes APPROVED and is absorbed by its target month's payroll run.
     */
    public com.arudra.crm.entity.PayrollRequest approvePayrollRequest(Long id, User approver) {
        return approvePayrollRequest(id, approver, null);
    }

    /**
     * As above; {@code opts} only matters for an ALLOWANCE request: {@code amount} (HR may change it),
     * {@code alreadyPaid} (default true: the money was handed over), {@code paidOn}, {@code paidMode}.
     */
    @Transactional
    public com.arudra.crm.entity.PayrollRequest approvePayrollRequest(Long id, User approver, Map<String, Object> opts) {
        com.arudra.crm.entity.PayrollRequest r = payrollRequestRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Payroll request not found: " + id));
        if (!"PENDING".equalsIgnoreCase(r.getStatus())) {
            throw new IllegalStateException("Only a pending request can be approved.");
        }
        r.setApprovedBy(approver);
        r.setDecidedAt(LocalDateTime.now());
        String type = r.getRequestType() == null ? "" : r.getRequestType().toUpperCase();
        if ("ALLOWANCE".equals(type)) applyAllowanceApproval(r, opts);
        if ("ADVANCE".equals(type)) {
            EmployeeAdvance a = new EmployeeAdvance();
            a.setEmployee(r.getEmployee());
            a.setAmount(nz(r.getAmount()));
            a.setReason(r.getReason());
            a.setMonthlyRecovery(nz(r.getMonthlyRecovery()));
            a.setRecoveredAmount(BigDecimal.ZERO);
            a.setBalance(nz(r.getAmount()));
            a.setAdvanceDate(LocalDate.now());
            a.setStatus("APPROVED");
            a.setApprovedBy(approver);
            EmployeeAdvance savedAdv = advanceRepository.save(a);
            r.setConvertedAdvanceId(savedAdv.getId());
            r.setStatus("CONVERTED");
        } else if ("SET_RECOVERY".equals(type)) {
            // The employee proposed a monthly recovery plan; apply it to the target loan / advance now.
            if (r.getLoanId() != null) {
                EmployeeLoan loan = loanRepository.findById(r.getLoanId())
                        .orElseThrow(() -> new ResourceNotFoundException("Loan not found: " + r.getLoanId()));
                loan.setEmiAmount(nz(r.getAmount()));
                loanRepository.save(loan);
            } else if (r.getAdvanceId() != null) {
                EmployeeAdvance adv = advanceRepository.findById(r.getAdvanceId())
                        .orElseThrow(() -> new ResourceNotFoundException("Advance not found: " + r.getAdvanceId()));
                adv.setMonthlyRecovery(nz(r.getAmount()));
                advanceRepository.save(adv);
            } else {
                throw new IllegalStateException("Recovery-plan request has no target loan or advance.");
            }
            r.setStatus("APPLIED");
        } else {
            // REPAY / LOAN_REPAYMENT / ADVANCE_REPAYMENT / OTHER — absorbed by the target month's payroll run.
            r.setStatus("APPROVED");
        }
        com.arudra.crm.entity.PayrollRequest saved = payrollRequestRepository.save(r);
        // Approved after that month's payslip was generated (e.g. from the payslip editor)? Put it on now.
        if ("APPROVED".equals(saved.getStatus()) && saved.getTargetMonth() != null && saved.getTargetYear() != null) {
            salaryRepository.findByEmployeeIdAndMonthAndYear(saved.getEmployee().getId(), saved.getTargetMonth(), saved.getTargetYear())
                    .filter(rec -> !"PAID".equalsIgnoreCase(rec.getStatus()))
                    .ifPresent(this::absorbApprovedRequests);
        }
        if ("ALLOWANCE".equals(type)) {
            celebrations.give(r.getEmployee(), EmployeeCelebrationService.ALLOWANCE, "REQUEST", saved.getId(),
                    ("FOOD".equalsIgnoreCase(saved.getAllowanceType()) ? "Food" : "Travel") + " allowance",
                    nz(saved.getAmount()), null);
        }
        notifyEmployeeUser(r.getEmployee(), "Request Approved",
                "Your " + prettyRequestType(r.getRequestType()) + " request of " + saved.getAmount() + " was approved.");
        return saved;
    }

    /** Applies HR's choices on an allowance approval: final amount, and whether it was already paid out. */
    private void applyAllowanceApproval(com.arudra.crm.entity.PayrollRequest r, Map<String, Object> opts) {
        Object amt = opts == null ? null : opts.get("amount");
        if (amt != null && !amt.toString().isBlank()) {
            BigDecimal v;
            try { v = new BigDecimal(amt.toString().trim()); }
            catch (NumberFormatException e) { throw new IllegalArgumentException("Enter a valid amount."); }
            if (v.signum() <= 0) throw new IllegalArgumentException("Amount must be greater than zero.");
            r.setAmount(v);
        }
        Object paid = opts == null ? null : opts.get("alreadyPaid");
        boolean alreadyPaid = paid == null || Boolean.parseBoolean(paid.toString()); // default: handed over
        r.setAlreadyPaid(alreadyPaid);
        if (alreadyPaid) {
            Object on = opts == null ? null : opts.get("paidOn");
            try { r.setPaidOn(on == null || on.toString().isBlank() ? LocalDate.now() : LocalDate.parse(on.toString().trim())); }
            catch (java.time.format.DateTimeParseException e) { throw new IllegalArgumentException("Enter the paid date as yyyy-mm-dd."); }
            Object mode = opts == null ? null : opts.get("paidMode");
            String m = mode == null ? "CASH" : mode.toString().trim().toUpperCase();
            r.setPaidMode(List.of("CASH", "UPI", "BANK").contains(m) ? m : "CASH");
        } else {
            r.setPaidOn(null);
            r.setPaidMode(null);
        }
        if (r.getTargetMonth() == null || r.getTargetYear() == null) {
            LocalDate d = r.getRequestDate() != null ? r.getRequestDate() : LocalDate.now();
            r.setTargetMonth(d.getMonthValue());
            r.setTargetYear(d.getYear());
        }
    }

    @Transactional
    public com.arudra.crm.entity.PayrollRequest rejectPayrollRequest(Long id, User approver, String remarks) {
        com.arudra.crm.entity.PayrollRequest r = payrollRequestRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Payroll request not found: " + id));
        if (!"PENDING".equalsIgnoreCase(r.getStatus())) {
            throw new IllegalStateException("Only a pending request can be rejected.");
        }
        r.setStatus("REJECTED");
        r.setApprovedBy(approver);
        r.setDecidedAt(LocalDateTime.now());
        r.setAdminRemarks(remarks);
        com.arudra.crm.entity.PayrollRequest saved = payrollRequestRepository.save(r);
        notifyEmployeeUser(r.getEmployee(), "Request Rejected",
                "Your " + prettyRequestType(r.getRequestType()) + " request of " + saved.getAmount() + " was rejected."
                        + (remarks != null && !remarks.isBlank() ? " (" + remarks + ")" : ""));
        return saved;
    }

    /**
     * Absorb any APPROVED, month-targeted requests (LOAN_REPAYMENT / ADVANCE_REPAYMENT / OTHER) for this
     * employee into the given payslip. Returns {extraLoanRecovery, extraAdvanceRecovery,
     * extraOtherDeductions, extraOtherEarnings}. A loan/advance repayment reduces that balance and writes
     * a PayrollRecovery row; an OTHER DEBIT/CREDIT lands in other_deductions / other_earnings. Each applied
     * request is linked to the payslip so it is never taken twice. {@code rec} must already be persisted.
     * Runs within the caller's transaction.
     */
    private BigDecimal[] applyPayrollRequests(Long employeeId, int month, int year, SalaryRecord rec) {
        BigDecimal loanRec = BigDecimal.ZERO, advanceRec = BigDecimal.ZERO,
                otherDed = BigDecimal.ZERO, otherEarn = BigDecimal.ZERO,
                allowanceEarn = BigDecimal.ZERO, allowancePaid = BigDecimal.ZERO;
        for (com.arudra.crm.entity.PayrollRequest r : payrollRequestRepository
                .findByEmployeeIdAndStatusAndAppliedSalaryRecordIdIsNullAndIsDeletedFalse(employeeId, "APPROVED")) {
            // Respect the target period if the request set one (portal always does).
            if (r.getTargetMonth() != null && r.getTargetYear() != null
                    && !(r.getTargetMonth() == month && r.getTargetYear() == year)) continue;
            String type = r.getRequestType() == null ? "" : r.getRequestType().toUpperCase();
            BigDecimal amt = nz(r.getAmount());
            if (amt.signum() <= 0) { markApplied(r, rec); continue; }

            if ("ALLOWANCE".equals(type)) {
                // Travel / food allowance: an earning by name, plus a PAID line when it was already handed over.
                // One line per allowance kind however many requests there were; the per-request detail
                // (dates, who/when paid) stays on the requests, which the employee sees in the app.
                String name = "FOOD".equalsIgnoreCase(r.getAllowanceType()) ? "Food allowance" : "Travel allowance";
                addAllowanceLine(rec, "EARNING", name, amt);
                allowanceEarn = allowanceEarn.add(amt);
                if (r.isAlreadyPaid()) {
                    addAllowanceLine(rec, "PAID", name + " paid", amt);
                    allowancePaid = allowancePaid.add(amt);
                }
            } else if ("REPAY".equals(type)) {
                // "Repay money": pays down whatever they owe, oldest debt first (capped at the balance).
                BigDecimal[] parts = repayOwed(employeeId, amt, rec);
                advanceRec = advanceRec.add(parts[0]);
                loanRec = loanRec.add(parts[1]);
            } else if ("LOAN_REPAYMENT".equals(type)) {
                EmployeeLoan loan = r.getLoanId() == null ? null : loanRepository.findById(r.getLoanId()).orElse(null);
                if (loan != null && "ACTIVE".equalsIgnoreCase(loan.getStatus()) && nz(loan.getBalance()).signum() > 0) {
                    BigDecimal take = amt.min(loan.getBalance());
                    loan.setRecoveredAmount(nz(loan.getRecoveredAmount()).add(take));
                    loan.setBalance(loan.getBalance().subtract(take));
                    if (loan.getBalance().signum() <= 0) loan.setStatus("CLOSED");
                    loanRepository.save(loan);
                    recoveryRepository.save(recovery(rec, "LOAN", loan.getId(), take));
                    loanRec = loanRec.add(take);
                } else {
                    otherDed = otherDed.add(amt); // no live loan — still apply the approved amount
                }
            } else if ("ADVANCE_REPAYMENT".equals(type)) {
                EmployeeAdvance adv = r.getAdvanceId() == null ? null : advanceRepository.findById(r.getAdvanceId()).orElse(null);
                if (adv != null && nz(adv.getBalance()).signum() > 0) {
                    BigDecimal take = amt.min(adv.getBalance());
                    adv.setRecoveredAmount(nz(adv.getRecoveredAmount()).add(take));
                    adv.setBalance(adv.getBalance().subtract(take));
                    adv.setStatus(adv.getBalance().signum() <= 0 ? "RECOVERED" : "RECOVERING");
                    advanceRepository.save(adv);
                    recoveryRepository.save(recovery(rec, "ADVANCE", adv.getId(), take));
                    advanceRec = advanceRec.add(take);
                } else {
                    otherDed = otherDed.add(amt); // no live advance — still apply the approved amount
                }
            } else if ("CREDIT".equalsIgnoreCase(r.getDirection())) {
                otherEarn = otherEarn.add(amt);
            } else {
                otherDed = otherDed.add(amt);
            }
            markApplied(r, rec);
        }
        return new BigDecimal[]{loanRec, advanceRec, otherDed, otherEarn, allowanceEarn, allowancePaid};
    }

    /** Adds {@code amount} to this payslip's allowance line of that kind, creating the line the first time. */
    private void addAllowanceLine(SalaryRecord rec, String category, String label, BigDecimal amount) {
        for (PayslipLineItem it : lineItemRepository.findBySalaryRecordIdAndIsDeletedFalseOrderByIdAsc(rec.getId())) {
            if ("ALLOWANCE".equals(it.getSource()) && category.equals(it.getCategory()) && label.equals(it.getLabel())) {
                it.setAmount(nz(it.getAmount()).add(amount));
                lineItemRepository.save(it);
                return;
            }
        }
        PayslipLineItem item = new PayslipLineItem();
        item.setSalaryRecord(rec);
        item.setCategory(category);
        item.setLabel(label.length() > 150 ? label.substring(0, 150) : label);
        item.setAmount(amount);
        item.setSource("ALLOWANCE");
        lineItemRepository.save(item);
    }

    /** Adds any approved, not-yet-applied requests for this payslip's month onto it and re-totals it. */
    private void absorbApprovedRequests(SalaryRecord rec) {
        BigDecimal[] req = applyPayrollRequests(rec.getEmployee().getId(), rec.getMonth(), rec.getYear(), rec);
        rec.setLoanRecovery(nz(rec.getLoanRecovery()).add(req[0]));
        rec.setAdvanceRecovery(nz(rec.getAdvanceRecovery()).add(req[1]));
        rec.setOtherDeductions(nz(rec.getOtherDeductions()).add(req[2]));
        rec.setOtherEarnings(nz(rec.getOtherEarnings()).add(req[3]));
        PayslipEditService.applyTotals(rec, lineItemRepository.findBySalaryRecordIdAndIsDeletedFalseOrderByIdAsc(rec.getId()));
        salaryRepository.save(rec);
    }

    /** Everything the employee still owes: open advances + active loans. */
    public BigDecimal owedBalance(Long employeeId) {
        BigDecimal total = BigDecimal.ZERO;
        for (EmployeeAdvance a : advanceRepository.findByEmployeeIdAndStatusInAndBalanceGreaterThanOrderByIdAsc(
                employeeId, ACTIVE_ADVANCE_STATES, BigDecimal.ZERO)) total = total.add(nz(a.getBalance()));
        for (EmployeeLoan l : loanRepository.findByEmployeeIdAndStatusAndBalanceGreaterThanOrderByIdAsc(
                employeeId, "ACTIVE", BigDecimal.ZERO)) total = total.add(nz(l.getBalance()));
        return total;
    }

    private record Debt(LocalDate date, Long id, EmployeeAdvance adv, EmployeeLoan loan) {}

    /**
     * Pays {@code amount} off what the employee owes, oldest debt first (advances and loans together),
     * writing a PayrollRecovery row per debt touched. Capped at what they owe.
     * Returns {advancePart, loanPart}.
     */
    private BigDecimal[] repayOwed(Long employeeId, BigDecimal amount, SalaryRecord rec) {
        List<Debt> debts = new ArrayList<>();
        for (EmployeeAdvance a : advanceRepository.findByEmployeeIdAndStatusInAndBalanceGreaterThanOrderByIdAsc(
                employeeId, ACTIVE_ADVANCE_STATES, BigDecimal.ZERO)) debts.add(new Debt(a.getAdvanceDate(), a.getId(), a, null));
        for (EmployeeLoan l : loanRepository.findByEmployeeIdAndStatusAndBalanceGreaterThanOrderByIdAsc(
                employeeId, "ACTIVE", BigDecimal.ZERO)) debts.add(new Debt(l.getDisbursedDate(), l.getId(), null, l));
        debts.sort(Comparator.comparing(Debt::date, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(Debt::id));
        BigDecimal left = nz(amount), adv = BigDecimal.ZERO, loan = BigDecimal.ZERO;
        for (Debt d : debts) {
            if (left.signum() <= 0) break;
            if (d.adv() != null) {
                EmployeeAdvance a = d.adv();
                BigDecimal take = left.min(nz(a.getBalance()));
                a.setRecoveredAmount(nz(a.getRecoveredAmount()).add(take));
                a.setBalance(nz(a.getBalance()).subtract(take));
                a.setStatus(a.getBalance().signum() <= 0 ? "RECOVERED" : "RECOVERING");
                advanceRepository.save(a);
                recoveryRepository.save(recovery(rec, "ADVANCE", a.getId(), take));
                adv = adv.add(take);
                left = left.subtract(take);
            } else {
                EmployeeLoan l = d.loan();
                BigDecimal take = left.min(nz(l.getBalance()));
                l.setRecoveredAmount(nz(l.getRecoveredAmount()).add(take));
                l.setBalance(nz(l.getBalance()).subtract(take));
                if (l.getBalance().signum() <= 0) l.setStatus("CLOSED");
                loanRepository.save(l);
                recoveryRepository.save(recovery(rec, "LOAN", l.getId(), take));
                loan = loan.add(take);
                left = left.subtract(take);
            }
        }
        return new BigDecimal[]{adv, loan};
    }

    /** Puts every recovery this payslip made back onto its advance / loan and removes the rows. */
    private void reverseRecoveries(Long salaryRecordId) {
        List<PayrollRecovery> recoveries = recoveryRepository.findBySalaryRecordId(salaryRecordId);
        for (PayrollRecovery pr : recoveries) {
            BigDecimal amt = nz(pr.getAmount());
            if ("ADVANCE".equalsIgnoreCase(pr.getSourceType())) {
                advanceRepository.findById(pr.getSourceId()).ifPresent(a -> {
                    a.setBalance(nz(a.getBalance()).add(amt));
                    a.setRecoveredAmount(nz(a.getRecoveredAmount()).subtract(amt).max(BigDecimal.ZERO));
                    a.setStatus(nz(a.getRecoveredAmount()).signum() > 0 ? "RECOVERING" : "APPROVED");
                    advanceRepository.save(a);
                });
            } else if ("LOAN".equalsIgnoreCase(pr.getSourceType())) {
                loanRepository.findById(pr.getSourceId()).ifPresent(l -> {
                    l.setBalance(nz(l.getBalance()).add(amt));
                    l.setRecoveredAmount(nz(l.getRecoveredAmount()).subtract(amt).max(BigDecimal.ZERO));
                    l.setStatus("ACTIVE");
                    loanRepository.save(l);
                });
            }
        }
        recoveryRepository.deleteAll(recoveries);
        recoveryRepository.flush();
    }

    /**
     * HR changed the payslip's "Repayment of what they owe": undo this payslip's recoveries and take the
     * new amount instead (oldest debt first, capped at what's owed). Sets advance/loan recovery on
     * {@code rec}; the caller re-totals and saves. Returns the amount actually taken.
     */
    @Transactional
    public BigDecimal setRepayment(SalaryRecord rec, BigDecimal amount) {
        reverseRecoveries(rec.getId());
        BigDecimal[] parts = repayOwed(rec.getEmployee().getId(), nz(amount).max(BigDecimal.ZERO), rec);
        rec.setAdvanceRecovery(parts[0]);
        rec.setLoanRecovery(parts[1]);
        return parts[0].add(parts[1]);
    }

    /** Waiting (PENDING) money requests for an employee — approved/rejected from Generate or the editor. */
    public List<Map<String, Object>> pendingRequests(Long employeeId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (com.arudra.crm.entity.PayrollRequest r : payrollRequestRepository.findByEmployeeIdAndIsDeletedFalseOrderByIdDesc(employeeId)) {
            if (!"PENDING".equalsIgnoreCase(r.getStatus())) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("requestType", r.getRequestType());
            m.put("amount", r.getAmount());
            m.put("reason", r.getReason());
            m.put("direction", r.getDirection());
            m.put("monthlyRecovery", r.getMonthlyRecovery());
            m.put("targetMonth", r.getTargetMonth());
            m.put("targetYear", r.getTargetYear());
            out.add(m);
        }
        return out;
    }

    private void markApplied(com.arudra.crm.entity.PayrollRequest r, SalaryRecord rec) {
        r.setStatus("APPLIED");
        r.setAppliedSalaryRecordId(rec.getId());
        payrollRequestRepository.save(r);
    }

    private static String prettyRequestType(String type) {
        if (type == null) return "payroll";
        switch (type.toUpperCase()) {
            case "ADVANCE": return "borrow";
            case "REPAY": return "repayment";
            case "LOAN_REPAYMENT": return "loan repayment";
            case "ADVANCE_REPAYMENT": return "advance repayment";
            case "SET_RECOVERY": return "recovery-plan";
            case "OTHER": return "payroll adjustment";
            default: return type.toLowerCase();
        }
    }

    // ============================================================ payroll run (hours-based)
    /*
     * Every payslip starts from the employee's attendance HOURS for the month. The same hours are then
     * priced two ways and HR picks one per employee at generate time:
     *   HOURLY  — regular hours × hourly rate (weekend/holiday/night rates honoured) + OT hours × OT rate.
     *   MONTHLY — monthly salary ÷ standard hours × regular hours worked (capped at the full salary)
     *             + OT hours × OT rate.
     * Standard hours = standard daily hours × the employee's working days/month. An employee without an explicit
     * hourly rate gets one derived from the monthly salary, so both options can always be compared.
     * No PF/ESI/PT and no salary structure — extras go on the payslip as named line items.
     */

    /** Hours for the month, priced both ways. A null total means that basis can't be used (no rate / no salary). */
    private static final class PayCalc {
        BigDecimal workedHours, regularHours, overtimeHours;
        int attendanceDays;
        BigDecimal pendingHours = BigDecimal.ZERO; // flagged punches awaiting approval — not paid yet
        int pendingSessions;
        BigDecimal standardHours, monthlySalary;
        // HOURLY
        BigDecimal hourlyRate, hourlyOtRate, hourlyRegular, hourlyOt;
        String rateSource; // EXPLICIT | DERIVED | NONE
        // MONTHLY
        BigDecimal monthlyPerHour, monthlyOtRate, monthlyRegular, monthlyOt;

        boolean canPay(String basis) {
            return "HOURLY".equals(basis) ? hourlyRegular != null : monthlyRegular != null;
        }
    }

    private PayCalc calculate(Employee e, YearMonth ym) {
        PayCalc c = new PayCalc();
        Map<String, Object> sum = timeService.hourlySummary(e, ym.atDay(1), ym.atEndOfMonth());
        c.workedHours = (BigDecimal) sum.get("workedHours");
        c.regularHours = (BigDecimal) sum.get("regularHours");
        c.overtimeHours = (BigDecimal) sum.get("overtimeHours");
        c.attendanceDays = (int) sum.get("attendanceDays");
        c.pendingHours = (BigDecimal) sum.getOrDefault("pendingHours", BigDecimal.ZERO);
        c.pendingSessions = (int) sum.getOrDefault("pendingSessions", 0);

        BigDecimal stdDaily = stdDailyHours(e);
        BigDecimal otMult = e.getOvertimeMultiplier() != null && e.getOvertimeMultiplier().signum() > 0
                ? e.getOvertimeMultiplier() : new BigDecimal("1.5");
        BigDecimal explicitOt = e.getOvertimeRate() != null && e.getOvertimeRate().signum() > 0 ? e.getOvertimeRate() : null;
        c.standardHours = stdDaily.multiply(BigDecimal.valueOf(workingDays(e))).setScale(2, RoundingMode.HALF_UP);
        c.monthlySalary = nz(e.getBaseSalary());

        // MONTHLY: salary spread over the standard hours; pay the hours actually worked, never above the salary.
        if (c.monthlySalary.signum() > 0 && c.standardHours.signum() > 0) {
            BigDecimal perHour = c.monthlySalary.divide(c.standardHours, 4, RoundingMode.HALF_UP);
            c.monthlyPerHour = perHour.setScale(2, RoundingMode.HALF_UP);
            c.monthlyOtRate = explicitOt != null ? explicitOt : perHour.multiply(otMult).setScale(2, RoundingMode.HALF_UP);
            c.monthlyRegular = c.regularHours.compareTo(c.standardHours) >= 0 ? c.monthlySalary
                    : c.regularHours.multiply(perHour).setScale(2, RoundingMode.HALF_UP);
            c.monthlyOt = c.overtimeHours.multiply(c.monthlyOtRate).setScale(2, RoundingMode.HALF_UP);
        }

        // HOURLY: explicit rate (attendance already priced it, incl. weekend/holiday rates) or derived from salary.
        if (e.getHourlyRate() != null && e.getHourlyRate().signum() > 0) {
            c.rateSource = "EXPLICIT";
            c.hourlyRate = e.getHourlyRate();
            c.hourlyOtRate = EmployeeTimeService.overtimeRate(e);
            c.hourlyRegular = (BigDecimal) sum.get("regularEarnings");
            c.hourlyOt = (BigDecimal) sum.get("overtimeEarnings");
        } else if (c.monthlyPerHour != null) {
            c.rateSource = "DERIVED";
            c.hourlyRate = c.monthlyPerHour;
            c.hourlyOtRate = c.monthlyOtRate;
            c.hourlyRegular = c.regularHours.multiply(c.hourlyRate).setScale(2, RoundingMode.HALF_UP);
            c.hourlyOt = c.overtimeHours.multiply(c.hourlyOtRate).setScale(2, RoundingMode.HALF_UP);
        } else {
            c.rateSource = "NONE";
        }
        return c;
    }

    /** The employee's usual basis (last one used / set in wage settings), falling back to whichever is payable. */
    private static String defaultBasis(Employee e, PayCalc c) {
        String t = e.getSalaryType() == null ? "" : e.getSalaryType().trim().toUpperCase();
        String pref = "HOURLY".equals(t) || "MONTHLY".equals(t) ? t
                : (e.getHourlyRate() != null && e.getHourlyRate().signum() > 0 ? "HOURLY" : "MONTHLY");
        if (c.canPay(pref)) return pref;
        String other = "HOURLY".equals(pref) ? "MONTHLY" : "HOURLY";
        return c.canPay(other) ? other : null;
    }

    /**
     * Side-by-side preview for the generate screen: every payroll-enabled employee's hours for the month
     * with what they'd earn on HOURLY vs MONTHLY, their usual basis, and any payslip already generated.
     * Base pay only — approved bonuses, deductions and recoveries apply equally to both choices.
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> payrollPreview(int month, int year) {
        YearMonth ym = YearMonth.of(year, month);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Employee e : employeeRepository.findByPayrollEnabledTrueAndIsDeletedFalse()) {
            Map<String, Object> m = previewRow(e, calculate(e, ym));
            m.put("pendingRequests", pendingRequests(e.getId()));
            m.put("owed", owedBalance(e.getId()));
            salaryRepository.findByEmployeeIdAndMonthAndYear(e.getId(), month, year).ifPresent(r -> {
                m.put("recordId", r.getId());
                m.put("status", r.getStatus());
                m.put("payType", r.getPayType());
                m.put("netSalary", r.getNetSalary());
            });
            out.add(m);
        }
        return out;
    }

    /**
     * What-if for the Wage & basis dialog: this employee's real hours for the month, priced with the
     * settings currently being edited (nothing is saved). Same shape as a {@link #payrollPreview} row.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> wagePreview(Long employeeId, int month, int year, Employee draft) {
        Employee saved = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found: " + employeeId));
        Employee e = new Employee(); // detached copy — never persisted
        org.springframework.beans.BeanUtils.copyProperties(saved, e);
        if (draft != null) applyWageSettings(e, draft);
        return previewRow(e, calculate(e, YearMonth.of(year, month)));
    }

    private Map<String, Object> previewRow(Employee e, PayCalc c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("employeeId", e.getId());
        m.put("name", ((e.getFirstName() == null ? "" : e.getFirstName()) + " "
                + (e.getLastName() == null ? "" : e.getLastName())).trim());
        m.put("employeeCode", e.getEmployeeCode());
        m.put("designation", e.getDesignation());
        m.put("workedHours", c.workedHours);
        m.put("regularHours", c.regularHours);
        m.put("overtimeHours", c.overtimeHours);
        m.put("attendanceDays", c.attendanceDays);
        m.put("pendingHours", c.pendingHours);
        m.put("pendingSessions", c.pendingSessions);
        m.put("standardHours", c.standardHours);
        m.put("defaultBasis", defaultBasis(e, c));

        Map<String, Object> h = new LinkedHashMap<>();
        h.put("available", c.hourlyRegular != null);
        h.put("rate", c.hourlyRate);
        h.put("overtimeRate", c.hourlyOtRate);
        h.put("rateSource", c.rateSource);
        h.put("regular", c.hourlyRegular);
        h.put("overtime", c.hourlyOt);
        h.put("total", c.hourlyRegular == null ? null : c.hourlyRegular.add(c.hourlyOt));
        m.put("hourly", h);

        Map<String, Object> mo = new LinkedHashMap<>();
        mo.put("available", c.monthlyRegular != null);
        mo.put("salary", c.monthlySalary);
        mo.put("perHour", c.monthlyPerHour);
        mo.put("overtimeRate", c.monthlyOtRate);
        mo.put("regular", c.monthlyRegular);
        mo.put("overtime", c.monthlyOt);
        mo.put("total", c.monthlyRegular == null ? null : c.monthlyRegular.add(c.monthlyOt));
        m.put("monthly", mo);
        m.put("workingDaysPerMonth", workingDays(e));
        return m;
    }

    private int workingDays(Employee e) {
        if (e.getWorkingDaysPerMonth() != null && e.getWorkingDaysPerMonth() > 0) return e.getWorkingDaysPerMonth();
        int d = settingAmount(K_WORKING_DAYS).intValue();
        return d > 0 ? d : STANDARD_WORKING_DAYS;
    }

    /** Standard hours/day: the employee's own, else the Pay rules default, else 8. */
    private BigDecimal stdDailyHours(Employee e) {
        if (e.getStandardDailyHours() != null && e.getStandardDailyHours().signum() > 0) return e.getStandardDailyHours();
        BigDecimal d = settingAmount(K_DAILY_HOURS);
        return d.signum() > 0 ? d : new BigDecimal("8");
    }

    /**
     * Generate one month's payslip for an employee on the chosen basis (HOURLY | MONTHLY; null ⇒ their
     * usual basis). Idempotent per (employee, month, year) so recoveries are never applied twice. Absorbs
     * approved bonuses, manual deductions, advance/loan recovery and approved employee requests once,
     * linking each to this payslip. The chosen basis is remembered as the employee's usual basis.
     * Starts PENDING → {@link #approvePayroll} → {@link #markPaid}.
     */
    @Transactional
    public SalaryRecord generatePayslip(Long employeeId, int month, int year, String basis) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found: " + employeeId));
        salaryRepository.findByEmployeeIdAndMonthAndYear(employeeId, month, year).ifPresent(existing -> {
            throw new IllegalStateException("Payroll already generated for this employee for " + month + "/" + year);
        });

        YearMonth ym = YearMonth.of(year, month);
        PayCalc c = calculate(employee, ym);
        String b = basis == null || basis.isBlank() ? defaultBasis(employee, c) : basis.trim().toUpperCase();
        if (b == null) {
            throw new IllegalArgumentException("Set a monthly salary or an hourly rate for this employee first.");
        }
        if (!"HOURLY".equals(b) && !"MONTHLY".equals(b)) {
            throw new IllegalArgumentException("Pay basis must be HOURLY or MONTHLY.");
        }
        if (!c.canPay(b)) {
            throw new IllegalArgumentException("HOURLY".equals(b)
                    ? "Set an hourly rate (or a monthly salary) for this employee first."
                    : "Set a monthly salary for this employee first.");
        }
        boolean hourly = "HOURLY".equals(b);
        BigDecimal regularEarnings = hourly ? c.hourlyRegular : c.monthlyRegular;
        BigDecimal overtimeEarnings = hourly ? c.hourlyOt : c.monthlyOt;

        // Persist the shell first (net_salary is NOT NULL, and bonus/deduction/recovery rows FK it).
        SalaryRecord rec = new SalaryRecord();
        rec.setEmployee(employee);
        rec.setMonth(month);
        rec.setYear(year);
        rec.setPayType(b);
        rec.setBasic(BigDecimal.ZERO);        // all pay is in regularEarnings — no fixed components
        rec.setHra(BigDecimal.ZERO);
        rec.setAllowances(BigDecimal.ZERO);
        rec.setHourlyRate(hourly ? c.hourlyRate : c.monthlyPerHour);
        rec.setOvertimeRate(hourly ? c.hourlyOtRate : c.monthlyOtRate);
        if (!hourly) {
            rec.setMonthlySalary(c.monthlySalary);
            rec.setStandardHours(c.standardHours);
        }
        rec.setWorkedHours(c.workedHours);
        rec.setRegularHours(c.regularHours);
        rec.setOvertimeHours(c.overtimeHours);
        rec.setRegularEarnings(regularEarnings);
        rec.setOvertimeAmount(overtimeEarnings);
        rec.setAttendanceDays(c.attendanceDays);
        rec.setWorkingDays(BigDecimal.valueOf(ym.lengthOfMonth()));
        rec.setPaidDays(BigDecimal.valueOf(c.attendanceDays));
        rec.setStatus("PENDING");
        rec.setGeneratedAt(LocalDateTime.now());
        rec.setPayslipNumber(String.format("PS-%04d%02d-%d", year, month, employeeId));
        rec.setNetSalary(regularEarnings.add(overtimeEarnings)); // provisional
        rec = salaryRepository.save(rec);

        // Approved, unpaid bonuses (project / manual / incentive) — absorb once, link to this payslip.
        // Google-review (QR) rewards are INCENTIVE bonuses too, but get their own counted line.
        BigDecimal projectBonus = BigDecimal.ZERO, manualBonus = BigDecimal.ZERO, incentive = BigDecimal.ZERO;
        List<BigDecimal> reviewRewards = new ArrayList<>();
        // The attendance bar (X days of Y hrs, or total hrs ÷ X ≥ Y) gates only the attendance bonus.
        boolean reviewsOn = lineOn(PayslipSettingsService.REVIEW_REWARD);
        if (Boolean.TRUE.equals(employee.getBonusEligible())) {
            List<EmployeeBonus> approved = bonusRepository
                    .findByEmployeeIdAndStatusAndPaidSalaryRecordIdIsNullAndIsDeletedFalse(employeeId, "APPROVED");
            Set<Long> reviewBonusIds = new HashSet<>();
            if (!approved.isEmpty()) {
                for (EmployeeReview r : employeeReviewRepository
                        .findByRewardBonusIdIn(approved.stream().map(EmployeeBonus::getId).toList())) {
                    reviewBonusIds.add(r.getRewardBonusId());
                }
            }
            for (EmployeeBonus bo : approved) {
                // Review rewards HR switched off stay APPROVED, so they pay once the line is switched back on.
                if (!reviewsOn && reviewBonusIds.contains(bo.getId())) continue;
                BigDecimal amt = nz(bo.getAmount());
                if (reviewBonusIds.contains(bo.getId())) reviewRewards.add(amt);
                else if ("INCENTIVE".equalsIgnoreCase(bo.getBonusType())) incentive = incentive.add(amt);
                else if (bo.getProject() != null || "PROJECT_COMPLETION".equalsIgnoreCase(bo.getBonusType()))
                    projectBonus = projectBonus.add(amt);
                else manualBonus = manualBonus.add(amt);
                bo.setStatus("PAID");
                bo.setPaidAt(LocalDateTime.now());
                bo.setPaidSalaryRecordId(rec.getId());
                bonusRepository.save(bo);
            }
        }

        // Approved, unapplied manual deductions (respect a target period if the deduction set one).
        BigDecimal manualDeduction = BigDecimal.ZERO;
        for (EmployeeDeduction dd : deductionRepository
                .findByEmployeeIdAndStatusAndAppliedSalaryRecordIdIsNullAndIsDeletedFalse(employeeId, "APPROVED")) {
            if (dd.getTargetMonth() != null && dd.getTargetYear() != null
                    && !(dd.getTargetMonth() == month && dd.getTargetYear() == year)) continue;
            manualDeduction = manualDeduction.add(nz(dd.getAmount()));
            dd.setStatus("APPLIED");
            dd.setAppliedSalaryRecordId(rec.getId());
            deductionRepository.save(dd);
        }

        // Borrowed money is NOT deducted automatically. It comes off only through (a) an approved "Repay money"
        // request for this month (applied just below) or (b) the repayment HR types into the payslip editor.
        BigDecimal advanceRecovery = BigDecimal.ZERO;
        BigDecimal loanRecovery = BigDecimal.ZERO;

        // Employee-raised, approved requests for this month (extra loan/advance repayment, other debit/credit).
        BigDecimal[] req = applyPayrollRequests(employeeId, month, year, rec);
        loanRecovery = loanRecovery.add(req[0]);
        advanceRecovery = advanceRecovery.add(req[1]);
        BigDecimal reqOtherDed = req[2];
        BigDecimal reqOtherEarn = req[3];
        BigDecimal allowanceEarn = req[4];
        rec.setAlreadyPaid(req[5]);

        // Counted reward lines (stored as payslip line items so the portal + PDF list them by name).
        BigDecimal rewardLines = addCountedLine(rec, lineName(PayslipSettingsService.REVIEW_REWARD), "review", reviewRewards);
        rewardLines = rewardLines.add(addLeadRewardLine(employee, rec, ym));
        // The project incentive is for anyone on the project team: no bonus-eligible or attendance rule.
        rewardLines = rewardLines.add(addProjectIncentiveLine(employee, rec, ym));
        if (Boolean.TRUE.equals(employee.getBonusEligible())) {
            rewardLines = rewardLines.add(addAttendanceBonusLine(employee, rec, ym))
                    .add(addPerformanceBonusLine(employee, rec));
        }

        rec.setRemarks(incentiveNote(employee, ym, rewardLines, rec.getRemarks()));

        // HR's preset allowance / deduction lines (Payslip settings) — percent lines use regular + overtime pay.
        BigDecimal[] preset = addPresetLines(employee, rec, b, regularEarnings.add(overtimeEarnings));

        BigDecimal gross = regularEarnings.add(overtimeEarnings).add(projectBonus).add(manualBonus)
                .add(incentive).add(reqOtherEarn).add(rewardLines).add(preset[0]).add(allowanceEarn);
        BigDecimal totalDeductions = manualDeduction.add(advanceRecovery).add(loanRecovery).add(reqOtherDed)
                .add(preset[1]);
        rec.setProjectBonus(projectBonus);
        rec.setManualBonus(manualBonus);
        rec.setBonus(projectBonus.add(manualBonus));
        rec.setIncentive(incentive);
        rec.setOtherEarnings(reqOtherEarn);
        rec.setGrossEarnings(gross);
        rec.setManualDeduction(manualDeduction);
        rec.setOtherDeductions(manualDeduction.add(reqOtherDed));
        rec.setAdvanceRecovery(advanceRecovery);
        rec.setLoanRecovery(loanRecovery);
        rec.setTotalDeductions(totalDeductions);
        rec.setDeductions(totalDeductions);
        rec.setNetSalary(gross.subtract(totalDeductions));
        rec = salaryRepository.save(rec);

        // Remember the choice so next month's preview defaults to it.
        if (!b.equalsIgnoreCase(employee.getSalaryType())) {
            employee.setSalaryType(b);
            employeeRepository.save(employee);
        }
        if (PREVIEWING.get() == null) notifyEmployeePayslip(rec, "GENERATED");
        return rec;
    }

    /** One-line reason the project incentive is zero for this employee and month. */
    private String projectReason(Employee employee, YearMonth ym) {
        BigDecimal pool = settingAmount(K_PROJECT_INCENTIVE);
        if (pool.signum() <= 0) return "Projects: per-project amount is 0 in Pay rules.";
        if (!lineOn(PayslipSettingsService.PROJECT_INCENTIVE)) return "Projects: the line is switched off in Payslip settings.";
        User u = employee.getEmail() == null ? null : userRepository.findByEmail(employee.getEmail()).orElse(null);
        if (u == null) return "Projects: no login found for the employee's email.";
        int earned = 0, already = 0, anyMonth = 0;
        for (Map.Entry<Long, YearMonth> en : projectIncentiveMonths(u).entrySet()) {
            anyMonth++;
            if (!dueOnPayslip(en.getValue(), ym)) continue;
            earned++;
            Integer paid = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM project_completion_incentives WHERE project_id = ? AND employee_id = ?",
                    Integer.class, en.getKey(), employee.getId());
            if (paid != null && paid > 0) already++;
        }
        if (anyMonth == 0) return "Projects: employee is not on any project's Execution/Installation team.";
        if (earned == 0) return "Projects: none of their projects finished by " + ym + " (tasks not all completed yet).";
        return "Projects: " + earned + " earned by " + ym + ", " + already + " already paid.";
    }

    /** One-line reason the lead reward is zero for this employee and month. */
    private String leadReason(Employee employee, YearMonth ym) {
        BigDecimal rate = settingAmount(K_LEAD_REWARD);
        if (rate.signum() <= 0) return "Leads: per-lead amount is 0 in Pay rules.";
        if (!lineOn(PayslipSettingsService.LEAD_REWARD)) return "Leads: the line is switched off in Payslip settings.";
        User u = employee.getEmail() == null ? null : userRepository.findByEmail(employee.getEmail()).orElse(null);
        if (u == null) return "Leads: no login found for the employee's email.";
        int qualified = 0, paid = 0;
        for (LeadShare x : leadShares(u, rate, ym.atEndOfMonth())) {
            if (!dueOnPayslip(leadQualifiedMonth(x.lead(), u.getId()), ym)) continue;
            qualified++;
            if (x.paid()) paid++;
        }
        return qualified == 0 ? "Leads: no completed Lead Works task by " + ym + "."
                : "Leads: " + qualified + " qualified by " + ym + ", " + paid + " already paid.";
    }

    /** Says on the payslip why work incentives were not added (attendance short, or no amounts set). */
    private String incentiveNote(Employee employee, YearMonth ym, BigDecimal added, String existing) {
        if (added.signum() > 0) return existing;
        String why;
        why = "No work incentive added. " + projectReason(employee, ym) + " " + leadReason(employee, ym);
        return existing == null || existing.isBlank() ? why : existing + " " + why;
    }

    /**
     * Adds the enabled default lines that apply to this employee and basis as PRESET line items.
     * Returns {earnings, deductions} totals so the caller can fold them into gross / deductions.
     * A deduction can't push pay below zero: it is capped at what has been earned so far.
     */
    private BigDecimal[] addPresetLines(Employee employee, SalaryRecord rec, String basis, BigDecimal basePay) {
        BigDecimal earn = BigDecimal.ZERO, ded = BigDecimal.ZERO;
        for (PayslipSettingsService.DefaultLine l : payslipSettings.get().getLines()) {
            if (!l.isEnabled()) continue;
            if (!l.getEmployeeIds().isEmpty() && !l.getEmployeeIds().contains(employee.getId())) continue;
            if (!l.getBasis().isEmpty() && !l.getBasis().equals(basis)) continue;
            BigDecimal amt = "PERCENT".equals(l.getType())
                    ? basePay.multiply(l.getValue()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
                    : l.getValue().setScale(2, RoundingMode.HALF_UP);
            if (amt.signum() <= 0) continue;
            PayslipLineItem item = new PayslipLineItem();
            item.setSalaryRecord(rec);
            item.setCategory(l.getCategory());
            item.setLabel("PERCENT".equals(l.getType())
                    ? l.getLabel() + " — " + l.getValue().stripTrailingZeros().toPlainString() + "%" : l.getLabel());
            item.setAmount(amt);
            item.setSource("PRESET");
            lineItemRepository.save(item);
            if ("EARNING".equals(l.getCategory())) earn = earn.add(amt); else ded = ded.add(amt);
        }
        return new BigDecimal[]{earn, ded};
    }

    /** Tells the employee their payslip is ready — only at the stage HR chose as the release point. */
    private void notifyEmployeePayslip(SalaryRecord rec, String stage) {
        PayslipSettingsService.Visibility v = payslipSettings.get().getVisibility();
        if (!v.isNotifyEmployee() || !stage.equals(v.getReleaseOn())) return;
        Employee e = rec.getEmployee();
        if (e == null || e.getEmail() == null) return;
        userRepository.findByEmail(e.getEmail()).ifPresent(u -> {
            if ("PAID".equals(stage)) return; // markPaid already sends "Salary Paid"
            notificationService.dispatch("Payslip ready",
                    "Your payslip for " + rec.getMonth() + "/" + rec.getYear() + " is ready to view.",
                    "SALARY", u.getId(), "/employee/salary");
        });
    }

    /**
     * A dry-run payslip for a month that has none yet: runs the real {@link #generatePayslip} logic (so
     * the figures match what HR's payroll run will produce) inside a transaction that is always rolled
     * back — no payslip, bonus/deduction/recovery link or balance change survives. Returned with status
     * PREVIEW and no payslip number. Throws if the month already has a payslip or pay isn't set up.
     */
    public SalaryRecord previewPayslip(Long employeeId, int month, int year) {
        org.springframework.transaction.support.TransactionTemplate tx =
                new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        PREVIEWING.set(Boolean.TRUE); // a dry run must not notify anyone
        try {
        return tx.execute(status -> {
            status.setRollbackOnly();
            SalaryRecord rec = generatePayslip(employeeId, month, year, null);
            rec.setLineItems(lineItemRepository.findBySalaryRecordIdAndIsDeletedFalseOrderByIdAsc(rec.getId()));
            rec.setStatus("PREVIEW");
            rec.setPayslipNumber(null);
            // The transaction is rolled back before JSON serialisation, so touch lazy links now.
            if (rec.getEmployee() != null) org.hibernate.Hibernate.initialize(rec.getEmployee().getWorkforce());
            return rec;
        });
        } finally {
            PREVIEWING.remove();
        }
    }

    /**
     * Who earns which incentive in a month, by the rules: for every payroll employee, where they stand on the
     * attendance rule and the incentive lines they get (from their payslip if one exists, else a dry run), with
     * the payslip note explaining anything missing. Changes nothing.
     */
    public List<Map<String, Object>> incentiveReport(int month, int year) {
        YearMonth ym = YearMonth.of(year, month);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Employee e : employeeRepository.findByPayrollEnabledTrueAndIsDeletedFalse()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("employeeId", e.getId());
            row.put("name", ((e.getFirstName() == null ? "" : e.getFirstName()) + " "
                    + (e.getLastName() == null ? "" : e.getLastName())).trim());
            row.put("employeeCode", e.getEmployeeCode());
            row.put("bonusEligible", Boolean.TRUE.equals(e.getBonusEligible()));
            IncentiveProgress ip = incentiveProgress(e, ym);
            Map<String, Object> att = new LinkedHashMap<>();
            att.put("enabled", ip.enabled());
            att.put("met", ip.met());
            att.put("qualifyingDays", ip.qualifyingDays());
            att.put("totalHours", Math.round(ip.totalHours() * 10) / 10.0);
            att.put("daysNeeded", ip.minDays());
            att.put("hoursPerDay", ip.hoursPerDay());
            att.put("totalHoursNeeded", ip.minDays() * ip.hoursPerDay());
            row.put("attendance", att);
            try {
                SalaryRecord existing = salaryRepository.findByEmployeeIdAndMonthAndYear(e.getId(), month, year).orElse(null);
                SalaryRecord rec = existing != null ? existing : previewPayslip(e.getId(), month, year);
                List<PayslipLineItem> items = existing != null
                        ? lineItemRepository.findBySalaryRecordIdAndIsDeletedFalseOrderByIdAsc(existing.getId())
                        : rec.getLineItems();
                List<Map<String, Object>> lines = new ArrayList<>();
                BigDecimal total = BigDecimal.ZERO;
                for (PayslipLineItem it : items == null ? List.<PayslipLineItem>of() : items) {
                    if (!"AUTO".equals(it.getSource()) || !"EARNING".equals(it.getCategory())) continue;
                    lines.add(Map.of("label", it.getLabel(), "amount", nz(it.getAmount())));
                    total = total.add(nz(it.getAmount()));
                }
                if (nz(rec.getIncentive()).signum() > 0) {
                    lines.add(Map.of("label", "Approved incentive bonuses", "amount", nz(rec.getIncentive())));
                    total = total.add(nz(rec.getIncentive()));
                }
                row.put("generated", existing != null);
                row.put("lines", lines);
                row.put("total", total);
                row.put("note", rec.getRemarks());
            } catch (RuntimeException ex) {
                row.put("error", ex.getMessage());
            }
            rows.add(row);
        }
        rows.sort((a, b) -> String.valueOf(a.get("name")).compareToIgnoreCase(String.valueOf(b.get("name"))));
        return rows;
    }

    /**
     * Read-only "what I earned" summary for the employee home page: leads collected, projects completed
     * and Google-review rewards, each split into paid (already on a payslip) and pending (earned, will
     * land on the next payslip). Rates are the same site settings the payslip run uses.
     */
    public Map<String, Object> rewardSummary(Employee employee) { return rewardSummary(employee, null); }

    /** Same summary limited to one month ({@code ym}; null = all time): leads by collected date, projects by completion, reviews by date. */
    public Map<String, Object> rewardSummary(Employee employee, YearMonth ym) {
        Map<String, Object> out = new LinkedHashMap<>();
        User u = employee.getEmail() == null ? null : userRepository.findByEmail(employee.getEmail()).orElse(null);

        // Leads collected (qualified = site location + photo set)
        BigDecimal leadRate = settingAmount("lead_collected_reward_amount");
        int leadPaid = 0, leadPending = 0, leadConverted = 0;
        BigDecimal leadPaidAmt = BigDecimal.ZERO, leadPendingAmt = BigDecimal.ZERO;
        if (u != null) {
            Long uid = u.getId();
            for (LeadShare x : leadShares(u, leadRate, null)) {
                YearMonth earned = leadQualifiedMonth(x.lead(), uid);
                if (ym != null && !ym.equals(earned)) continue;
                if (!x.paid() && !payable(earned)) continue;
                if (x.paid()) { leadPaid++; leadPaidAmt = leadPaidAmt.add(x.amount()); }
                else { leadPending++; leadPendingAmt = leadPendingAmt.add(x.amount()); }
            }
            org.springframework.data.jpa.domain.Specification<Lead> conv = (root, q, cb) ->
                    cb.equal(root.get("leadOwner").get("id"), uid);
            conv = conv.and(LeadSpecification.notDeleted()).and(
                    LeadSpecification.journeyStage(LeadSpecification.STAGE_PROJECT).or(
                            LeadSpecification.journeyStage(LeadSpecification.STAGE_COMPLETED)));
            if (ym == null) {
                leadConverted = (int) leadRepository.count(conv);
            } else {
                leadConverted = (int) leadRepository.findAll(conv).stream()
                        .filter(l -> l.getCreatedAt() != null && YearMonth.from(l.getCreatedAt()).equals(ym)).count();
            }
        }
        Map<String, Object> leadRow = rewardRow(leadRate, leadPaid, leadPending, "convertedCount", leadConverted);
        leadRow.put("paidAmount", leadPaidAmt);       // shares can be a split of the rate
        leadRow.put("pendingAmount", leadPendingAmt);
        out.put("leads", leadRow);

        // Projects completed as PM / assistant manager
        BigDecimal projRate = settingAmount(K_PROJECT_INCENTIVE);
        int projPaid = 0, projPending = 0;
        BigDecimal projPaidAmt = BigDecimal.ZERO, projPendingAmt = BigDecimal.ZERO;
        for (ProjectShare x : projectShares(employee, u, projRate)) {
            if (ym != null && !ym.equals(x.month())) continue;
            if (x.paid()) { projPaid++; projPaidAmt = projPaidAmt.add(x.amount()); }
            else { projPending++; projPendingAmt = projPendingAmt.add(x.amount()); }
        }
        Map<String, Object> proj = rewardRow(projRate, projPaid, projPending, null, 0);
        proj.put("paidAmount", projPaidAmt);
        proj.put("pendingAmount", projPendingAmt);
        out.put("projects", proj);

        // Google reviews: each rewarded review raised a bonus; PAID bonus = on a payslip already
        int revCount = 0, revPaid = 0, revPending = 0;
        BigDecimal revPaidAmt = BigDecimal.ZERO, revPendingAmt = BigDecimal.ZERO;
        for (EmployeeReview r : employeeReviewRepository.findByEmployeeIdAndIsDeletedFalseOrderByCreatedAtDesc(employee.getId())) {
            if (ym != null) {
                LocalDateTime earned = r.getGoogleVerifiedAt() != null ? r.getGoogleVerifiedAt() : r.getCreatedAt();
                if (earned == null || !YearMonth.from(earned).equals(ym)) continue;
            }
            if (Boolean.TRUE.equals(r.getGoogleVerified())) revCount++;
            if (r.getRewardBonusId() == null) continue;
            EmployeeBonus bo = bonusRepository.findById(r.getRewardBonusId()).orElse(null);
            BigDecimal amt = nz(r.getRewardAmount());
            if (bo != null && "PAID".equals(bo.getStatus())) { revPaid++; revPaidAmt = revPaidAmt.add(amt); }
            else { revPending++; revPendingAmt = revPendingAmt.add(amt); }
        }
        Map<String, Object> rev = new LinkedHashMap<>();
        rev.put("verifiedCount", revCount);
        rev.put("paidCount", revPaid);
        rev.put("pendingCount", revPending);
        rev.put("paidAmount", revPaidAmt);
        rev.put("pendingAmount", revPendingAmt);
        out.put("reviews", rev);

        BigDecimal paidTotal = ((BigDecimal) ((Map<String, Object>) out.get("leads")).get("paidAmount"))
                .add((BigDecimal) proj.get("paidAmount")).add(revPaidAmt);
        BigDecimal pendingTotal = ((BigDecimal) ((Map<String, Object>) out.get("leads")).get("pendingAmount"))
                .add((BigDecimal) proj.get("pendingAmount")).add(revPendingAmt);
        out.put("paidTotal", paidTotal);
        out.put("pendingTotal", pendingTotal);
        out.put("earnedTotal", paidTotal.add(pendingTotal));

        // Where this month's attendance stands against the work-incentive bar (for the employee's earnings card).
        YearMonth em = ym != null ? ym : YearMonth.now();
        IncentiveProgress ip = incentiveProgress(employee, em);
        Map<String, Object> elig = new LinkedHashMap<>();
        elig.put("enabled", ip.enabled());
        elig.put("met", ip.met());
        elig.put("daysNeeded", ip.minDays());
        elig.put("hoursPerDay", ip.hoursPerDay());
        elig.put("qualifyingDays", ip.qualifyingDays());
        elig.put("totalHours", Math.round(ip.totalHours() * 10) / 10.0);
        elig.put("totalHoursNeeded", ip.minDays() * ip.hoursPerDay());
        out.put("eligibility", elig);
        return out;
    }

    /** Admin view: the month's reward summary plus the individual leads collected (what info, when, how much, paid or not). */
    public Map<String, Object> employeeRewardDetail(Long employeeId, YearMonth ym) {
        Employee employee = employeeRepository.findById(employeeId).orElseThrow();
        Map<String, Object> out = rewardSummary(employee, ym);
        List<Map<String, Object>> items = new ArrayList<>();
        User u = employee.getEmail() == null ? null : userRepository.findByEmail(employee.getEmail()).orElse(null);
        if (u != null) {
            for (LeadShare x : leadShares(u, settingAmount("lead_collected_reward_amount"), null)) {
                if (ym != null && !ym.equals(leadQualifiedMonth(x.lead(), u.getId()))) continue;
                Lead l = x.lead();
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("leadId", l.getId());
                m.put("leadNumber", l.getLeadNumber());
                m.put("name", l.getName());
                m.put("siteAddress", l.getSiteAddress());
                m.put("hasLocation", notBlank(l.getGoogleMapLocation()) || notBlank(l.getSiteAddress()));
                m.put("amount", x.amount());
                m.put("paid", x.paid());
                items.add(m);
            }
        }
        out.put("leadItems", items);
        return out;
    }

    /** One project's incentive for one employee: the month it was earned and whether a payslip has paid it. */
    private record ProjectShare(Long projectId, YearMonth month, BigDecimal amount, boolean paid) {}

    /**
     * Every project incentive of this employee, paid or still due. A paid one is dated by when the project was
     * earned, not by the payslip that paid it, so a catch-up payment never inflates a later month.
     */
    private List<ProjectShare> projectShares(Employee employee, User u, BigDecimal rate) {
        Map<Long, ProjectShare> out = new LinkedHashMap<>();
        jdbc.query("SELECT project_id, amount, created_at FROM project_completion_incentives WHERE employee_id = ?", rs -> {
            Long pid = rs.getLong("project_id");
            BigDecimal amount = nz(rs.getBigDecimal("amount"));
            java.sql.Timestamp at = rs.getTimestamp("created_at");
            ProjectShare before = out.get(pid);
            if (before != null) amount = amount.add(before.amount());
            out.put(pid, new ProjectShare(pid, at == null ? null : YearMonth.from(at.toLocalDateTime()), amount, true));
        }, employee.getId());
        for (Map.Entry<Long, ProjectShare> en : out.entrySet()) {
            YearMonth earned = projectEarnedMonth(projectRepository.findById(en.getKey()).orElse(null));
            ProjectShare x = en.getValue();
            if (earned != null) en.setValue(new ProjectShare(x.projectId(), earned, x.amount(), true));
        }
        if (u != null && rate.signum() > 0) {
            for (Map.Entry<Long, YearMonth> en : projectIncentiveMonths(u).entrySet()) {
                if (out.containsKey(en.getKey()) || !payable(en.getValue())) continue;
                Set<Long> team = projectParticipantUserIds(en.getKey());
                if (!team.contains(u.getId())) continue;
                out.put(en.getKey(), new ProjectShare(en.getKey(), en.getValue(), projectShare(rate, team.size()), false));
            }
        }
        return new ArrayList<>(out.values());
    }

    /**
     * The employee's lead or project incentives with the tasks they completed on each, for the portal's
     * month-by-month list. A project they have completed tasks on but not yet earned is IN_PROGRESS.
     */
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public Map<String, Object> rewardHistory(Employee employee, boolean projects) {
        User u = employee.getEmail() == null ? null : userRepository.findByEmail(employee.getEmail()).orElse(null);
        List<TaskAssignment> done = u == null ? List.of() : taskAssignmentRepository.findByEmployeeId(u.getId()).stream()
                .filter(a -> a.getTask() != null && !Boolean.TRUE.equals(a.getIsDeleted())
                        && !Boolean.TRUE.equals(a.getTask().getIsDeleted())
                        && !"CANCELLED".equals(a.getTask().getStatus()) && "COMPLETED".equals(a.getStatus()))
                .toList();
        Map<Long, List<Map<String, Object>>> tasks = new LinkedHashMap<>();
        Map<Long, LocalDate> lastDone = new HashMap<>();
        for (TaskAssignment a : done) {
            Task t = a.getTask();
            Long key = projects ? (t.getProject() == null ? null : t.getProject().getId()) : t.getLeadId();
            if (key == null) continue;
            LocalDate date = a.getCompletedAt() != null ? a.getCompletedAt().toLocalDate() : t.getCompletedDate();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", t.getId());
            row.put("name", t.getTaskName());
            row.put("date", date == null ? null : date.toString());
            tasks.computeIfAbsent(key, k -> new ArrayList<>()).add(row);
            if (date != null) lastDone.merge(key, date, (x, y) -> x.isAfter(y) ? x : y);
        }
        tasks.values().forEach(list -> list.sort(Comparator.comparing(
                (Map<String, Object> m) -> String.valueOf(m.get("date") == null ? "" : m.get("date"))).reversed()));

        List<Map<String, Object>> items = new ArrayList<>();
        if (projects) {
            Set<Long> counted = new HashSet<>();
            for (ProjectShare x : projectShares(employee, u, settingAmount(K_PROJECT_INCENTIVE))) {
                counted.add(x.projectId());
                Project p = projectRepository.findById(x.projectId()).orElse(null);
                if (p == null) continue;
                items.add(historyItem(p.getId(), p.getProjectCode(), p.getProjectName(), x.month(), x.amount(),
                        x.paid() ? "PAID" : "PENDING", tasks.get(p.getId())));
            }
            for (Long pid : tasks.keySet()) {
                if (counted.contains(pid) || !lastDone.containsKey(pid)) continue;
                Project p = projectRepository.findById(pid).orElse(null);
                if (p == null || Boolean.TRUE.equals(p.getIsDeleted()) || "CANCELLED".equalsIgnoreCase(p.getStatus())
                        || projectEarnedMonth(p) != null) continue;
                items.add(historyItem(pid, p.getProjectCode(), p.getProjectName(), YearMonth.from(lastDone.get(pid)),
                        BigDecimal.ZERO, "IN_PROGRESS", tasks.get(pid)));
            }
        } else if (u != null) {
            for (LeadShare x : leadShares(u, settingAmount("lead_collected_reward_amount"), null)) {
                YearMonth earned = leadQualifiedMonth(x.lead(), u.getId());
                if (earned == null || (!x.paid() && !payable(earned))) continue;
                Lead l = x.lead();
                items.add(historyItem(l.getId(), l.getLeadNumber(), l.getName(), earned, x.amount(),
                        x.paid() ? "PAID" : "PENDING", tasks.get(l.getId())));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        return out;
    }

    private Map<String, Object> historyItem(Long id, String code, String name, YearMonth month, BigDecimal amount,
                                            String status, List<Map<String, Object>> tasks) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("code", code);
        m.put("name", name);
        m.put("month", month == null ? null : month.toString());
        m.put("amount", amount);
        m.put("status", status);
        m.put("tasks", tasks == null ? List.of() : tasks);
        return m;
    }

    private Map<String, Object> rewardRow(BigDecimal rate, int paid, int pending, String extraKey, int extra) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rate", rate);
        m.put("paidCount", paid);
        m.put("pendingCount", pending);
        m.put("paidAmount", rate.multiply(BigDecimal.valueOf(paid)));
        m.put("pendingAmount", rate.multiply(BigDecimal.valueOf(pending)));
        if (extraKey != null) m.put(extraKey, extra);
        return m;
    }

    /** One person's cut of a qualified lead's reward. */
    private record LeadShare(Lead lead, BigDecimal amount, boolean paid) {}

    /**
     * Who is paid for a qualified lead: only the members of its Lead Works task (never the lead owner as such).
     * They split the per-lead rate equally.
     */
    private Set<Long> leadRewardUserIds(Lead l) {
        Set<Long> ids = new LinkedHashSet<>();
        for (Task t : taskRepository.findByLeadId(l.getId())) {
            if (Boolean.TRUE.equals(t.getIsDeleted()) || !isLeadRewardTask(t)) continue;
            for (TaskAssignment a : taskAssignmentRepository.findByTaskId(t.getId())) {
                if (a.getEmployee() != null && earnedLeadTask(t, a)) ids.add(a.getEmployee().getId());
            }
        }
        return ids;
    }

    /** Every qualified lead this person earns a share of (by {@code upTo}, null = ever), paid or not. */
    private List<LeadShare> leadShares(User user, BigDecimal rate, LocalDate upTo) {
        Long uid = user.getId();
        Map<Long, Lead> candidates = new LinkedHashMap<>();
        // Task members only: a lead is a candidate through the person's own Lead Works assignment, not ownership.
        for (TaskAssignment a : taskAssignmentRepository.findByEmployeeId(uid)) {
            Task t = a.getTask();
            if (t == null || t.getLeadId() == null || !isLeadRewardTask(t) || !earnedLeadTask(t, a)
                    || candidates.containsKey(t.getLeadId())) continue;
            leadRepository.findById(t.getLeadId()).filter(l -> !Boolean.TRUE.equals(l.getIsDeleted()))
                    .ifPresent(l -> candidates.put(l.getId(), l));
        }
        List<LeadShare> out = new ArrayList<>();
        for (Lead l : candidates.values()) {
            Long rid = l.getLeadRewardSalaryRecordId();
            if (rid != null && rid > 0) { // settled under the old owner-only rule: already on a payslip
                if (l.getLeadOwner() != null && uid.equals(l.getLeadOwner().getId()))
                    out.add(new LeadShare(l, rate, true));
                continue;
            }
            // rid == 0 marks legacy leads that were never paid: whoever completed their Lead Works task
            // now earns it, counted in the month they completed it (same as any new lead).
            if (!leadIsQualified(l, upTo)) continue;
            Set<Long> people = leadRewardUserIds(l);
            if (!people.contains(uid)) continue;
            BigDecimal amount = rate.divide(BigDecimal.valueOf(people.size()), 2, RoundingMode.HALF_UP);
            Integer paid = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM lead_reward_shares WHERE lead_id = ? AND user_id = ?", Integer.class, l.getId(), uid);
            out.add(new LeadShare(l, amount, paid != null && paid > 0));
        }
        return out;
    }

    /**
     * Pays the employee their share of each qualified lead (they are on its Lead
     * Works task) up to the end of this month and not yet paid. Records each share against this
     * payslip so it is never counted twice. Returns the amount added (0 when the rate is unset).
     */
    private BigDecimal addLeadRewardLine(Employee employee, SalaryRecord rec, YearMonth ym) {
        BigDecimal rate = settingAmount("lead_collected_reward_amount");
        if (!lineOn(PayslipSettingsService.LEAD_REWARD) || rate.signum() <= 0 || employee.getEmail() == null) return BigDecimal.ZERO;
        User user = userRepository.findByEmail(employee.getEmail()).orElse(null);
        if (user == null) return BigDecimal.ZERO;
        // Every unpaid lead that qualified (for this person) in this month or an earlier one not yet paid.
        List<LeadShare> due = leadShares(user, rate, ym.atEndOfMonth()).stream()
                .filter(x -> !x.paid() && dueOnPayslip(leadQualifiedMonth(x.lead(), user.getId()), ym)).toList();
        if (due.isEmpty()) return BigDecimal.ZERO;
        for (LeadShare x : due) {
            jdbc.update("INSERT INTO lead_reward_shares (lead_id, user_id, salary_record_id, amount) VALUES (?,?,?,?)",
                    x.lead().getId(), user.getId(), rec.getId(), x.amount());
        }
        return addCountedLine(rec, lineName(PayslipSettingsService.LEAD_REWARD), "lead", due.stream().map(LeadShare::amount).toList());
    }

    /**
     * A lead earns its reward once it is completed (Lead Works) and the employee has set the site location (GPS pin or site
     * address) and added at least one document to it by {@code upTo} (null = ever).
     */
    private boolean leadIsQualified(Lead l, LocalDate upTo) {
        // Completing the Lead Works task is what earns the incentive — even if the employee confirmed
        // "complete anyway" without a location or photo.
        for (Task t : taskRepository.findByLeadId(l.getId())) {
            if (Boolean.TRUE.equals(t.getIsDeleted()) || t.getTaskTemplate() == null
                    || !EmployeeTaskService.LEAD_WORKS_CODE.equals(t.getTaskTemplate().getCode())) continue;
            for (TaskAssignment a : taskAssignmentRepository.findByTaskId(t.getId())) {
                if (earnedLeadTask(t, a)) {
                    LocalDateTime done = leadTaskDoneAt(t, a);
                    if (upTo == null || done == null || done.isBefore(upTo.plusDays(1).atStartOfDay())) return true;
                }
            }
        }
        boolean hasLocation = notBlank(l.getGoogleMapLocation()) || notBlank(l.getSiteAddress());
        if (!hasLocation) return false;
        LocalDateTime before = upTo == null ? null : upTo.plusDays(1).atStartOfDay();
        for (LeadDocument d : leadDocumentRepository.findByLeadId(l.getId())) {
            if (Boolean.TRUE.equals(d.getIsDeleted())) continue;
            if (before == null || d.getCreatedAt() == null || d.getCreatedAt().isBefore(before)) return true;
        }
        return false;
    }

    /** Month this person earned the lead reward: first document added, or their Lead Works completion if later. */
    private YearMonth leadQualifiedMonth(Lead l, Long userId) {
        LocalDateTime first = null;
        for (LeadDocument d : leadDocumentRepository.findByLeadId(l.getId())) {
            if (Boolean.TRUE.equals(d.getIsDeleted()) || d.getCreatedAt() == null) continue;
            if (first == null || d.getCreatedAt().isBefore(first)) first = d.getCreatedAt();
        }
        if (first == null) first = l.getCreatedAt();
        // An assignee earns it once they have completed Collect Requirement AND the lead qualified: the later of the two.
        for (Task t : taskRepository.findByLeadId(l.getId())) {
            if (Boolean.TRUE.equals(t.getIsDeleted()) || !isLeadRewardTask(t)) continue;
            for (TaskAssignment a : taskAssignmentRepository.findByTaskId(t.getId())) {
                if (a.getEmployee() == null || !userId.equals(a.getEmployee().getId()) || !earnedLeadTask(t, a)) continue;
                LocalDateTime done = leadTaskDoneAt(t, a);
                if (done != null && (first == null || done.isAfter(first))) first = done;
            }
        }
        return first == null ? null : YearMonth.from(first);
    }

    /** The lead task whose completion earns the lead incentive: Lead Works (current) or the retired Collect Requirement. */
    private static boolean isLeadRewardTask(Task t) {
        if (t.getTaskTemplate() == null) return false;
        String c = t.getTaskTemplate().getCode();
        return EmployeeTaskService.LEAD_WORKS_CODE.equals(c) || EmployeeTaskService.COLLECT_REQUIREMENT_CODE.equals(c);
    }

    /**
     * Whether this assignee earned a share: whoever completed the task themselves is paid as soon as they
     * complete it — no manager approval needed. An assignment closed together with the task (see
     * {@link TaskLifecycleService#CLOSED_WITH_TASK}) earns nothing when a teammate completed the task
     * themselves; but when nobody did — the office closed it, the lead was converted, or its project was
     * completed — the people working it still earn their share. Nobody earns on a cancelled task.
     */
    private boolean earnedLeadTask(Task t, TaskAssignment a) {
        if (Boolean.TRUE.equals(a.getIsDeleted())) return false;
        if (EmployeeTaskService.LEAD_WORKS_CODE.equals(t.getTaskTemplate().getCode())) {
            if ("CANCELLED".equals(t.getStatus()) || !"COMPLETED".equals(a.getStatus())) return false;
            if (!TaskLifecycleService.CLOSED_WITH_TASK.equals(a.getRemarks())) return true;
            return taskAssignmentRepository.findByTaskId(t.getId()).stream().noneMatch(o ->
                    !Boolean.TRUE.equals(o.getIsDeleted()) && "COMPLETED".equals(o.getStatus())
                            && !TaskLifecycleService.CLOSED_WITH_TASK.equals(o.getRemarks()));
        }
        return "COMPLETED".equals(a.getStatus());
    }

    /**
     * Incentives earned before this month were never meant to be paid (the scheme began in Oct 2026). From
     * then on, a payslip pays every unpaid lead/project earned in its month OR any earlier month, so work that
     * was finished after that month's payslip was generated is caught up on the next one instead of lost.
     */
    private static final YearMonth INCENTIVE_START = YearMonth.of(2026, 10);

    /** Whether an unpaid incentive earned in this month can still reach a payslip. */
    private static boolean payable(YearMonth earned) {
        return earned != null && !earned.isBefore(INCENTIVE_START);
    }

    private static boolean dueOnPayslip(YearMonth earned, YearMonth payslipMonth) {
        return earned != null && !earned.isAfter(payslipMonth) && !earned.isBefore(INCENTIVE_START);
    }

    /** When the person finished their part of the lead task (task completion date for the shared Lead Works). */
    private static LocalDateTime leadTaskDoneAt(Task t, TaskAssignment a) {
        if (EmployeeTaskService.LEAD_WORKS_CODE.equals(t.getTaskTemplate().getCode())) {
            if (a.getCompletedAt() != null) return a.getCompletedAt();
            return t.getCompletedDate() == null ? null : t.getCompletedDate().atStartOfDay();
        }
        return a.getCompletedAt();
    }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }

    private static final Set<String> PROJECT_REWARD_TASKS = Set.of("TT_PM_EXECUTION", "TT_PM_INSTALLATION");

    /**
     * Users who took part in the project's Execution or Installation task (a live assignment on either).
     * The project reward pool is split equally across them.
     */
    private Set<Long> projectParticipantUserIds(Long projectId) {
        Set<Long> ids = new LinkedHashSet<>();
        for (TaskAssignment a : taskAssignmentRepository.findByTaskProjectId(projectId)) {
            Task t = a.getTask();
            if (t == null || Boolean.TRUE.equals(t.getIsDeleted()) || t.getTaskTemplate() == null
                    || !PROJECT_REWARD_TASKS.contains(t.getTaskTemplate().getCode())) continue;
            if ("CANCELLED".equals(a.getStatus()) || "REJECTED".equals(a.getStatus())) continue;
            if (a.getEmployee() != null) ids.add(a.getEmployee().getId());
        }
        return ids;
    }

    /**
     * Month a project's incentive was earned: when all its Execution / Installation tasks are completed, or when
     * the project itself is completed, whichever came first. Null while neither has happened.
     */
    private YearMonth projectEarnedMonth(Project p) {
        if (p == null || Boolean.TRUE.equals(p.getIsDeleted()) || "CANCELLED".equalsIgnoreCase(p.getStatus())) return null;
        YearMonth done = null;
        if ("COMPLETED".equalsIgnoreCase(p.getStatus())) {
            done = p.getActualCompletionDate() != null ? YearMonth.from(p.getActualCompletionDate())
                    : p.getUpdatedAt() != null ? YearMonth.from(p.getUpdatedAt()) : null;
        }
        List<Task> tasks = taskRepository.findByProjectId(p.getId()).stream()
                .filter(t -> !Boolean.TRUE.equals(t.getIsDeleted()) && t.getTaskTemplate() != null
                        && PROJECT_REWARD_TASKS.contains(t.getTaskTemplate().getCode())
                        && !"CANCELLED".equals(t.getStatus()))
                .toList();
        if (!tasks.isEmpty() && tasks.stream().allMatch(t -> "COMPLETED".equals(t.getStatus()))) {
            LocalDate latest = null;
            for (Task t : tasks) {
                LocalDate d = t.getCompletedDate();
                if (d == null) {
                    for (TaskAssignment a : taskAssignmentRepository.findByTaskId(t.getId())) {
                        if (a.getCompletedAt() != null && (d == null || a.getCompletedAt().toLocalDate().isAfter(d)))
                            d = a.getCompletedAt().toLocalDate();
                    }
                }
                if (d != null && (latest == null || d.isAfter(latest))) latest = d;
            }
            YearMonth m = latest != null ? YearMonth.from(latest) : YearMonth.now();
            done = done == null || m.isBefore(done) ? m : done;
        }
        return done;
    }

    /**
     * Projects this person's team has earned the project incentive on, with the month it was earned (see
     * {@link #projectEarnedMonth}). Being on the project's Execution / Installation team is what makes it theirs.
     */
    private Map<Long, YearMonth> projectIncentiveMonths(User u) {
        Map<Long, YearMonth> out = new LinkedHashMap<>();
        Set<Long> projectIds = new LinkedHashSet<>();
        for (TaskAssignment a : taskAssignmentRepository.findByEmployeeId(u.getId())) {
            Task t = a.getTask();
            if (t == null || Boolean.TRUE.equals(t.getIsDeleted()) || Boolean.TRUE.equals(a.getIsDeleted())
                    || t.getProject() == null || t.getTaskTemplate() == null
                    || !PROJECT_REWARD_TASKS.contains(t.getTaskTemplate().getCode())
                    || "CANCELLED".equals(a.getStatus()) || "REJECTED".equals(a.getStatus())) continue;
            projectIds.add(t.getProject().getId());
        }
        for (Long pid : projectIds) {
            YearMonth m = projectEarnedMonth(projectRepository.findById(pid).orElse(null));
            if (m != null) out.put(pid, m);
        }
        return out;
    }

    /**
     * Admin view of a project's incentive: for each team member, their share and where it stands —
     * WAITING (their task isn't done yet), EARNED (done; goes on that month's payslip) or PAID (already on one).
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> projectIncentiveBreakdown(Long projectId) {
        BigDecimal pool = settingAmount(K_PROJECT_INCENTIVE);
        Set<Long> team = projectParticipantUserIds(projectId);
        BigDecimal share = projectShare(pool, team.size());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Long uid : team) {
            User u = userRepository.findById(uid).orElse(null);
            if (u == null) continue;
            Employee e = u.getEmail() == null ? null : employeeRepository.findByEmailIgnoreCaseAndIsDeletedFalse(u.getEmail()).orElse(null);
            YearMonth earned = projectIncentiveMonths(u).get(projectId);
            boolean paid = false;
            if (e != null) {
                Integer n = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM project_completion_incentives WHERE project_id = ? AND employee_id = ?",
                        Integer.class, projectId, e.getId());
                paid = n != null && n > 0;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("userId", uid);
            m.put("amount", share);
            m.put("state", paid ? "PAID" : earned != null ? "EARNED" : "WAITING");
            m.put("month", earned == null ? null : earned.toString());
            rows.add(m);
        }
        return rows;
    }

    /** One participant's equal share of the per-project reward pool. */
    private static BigDecimal projectShare(BigDecimal pool, int participants) {
        return participants <= 0 ? BigDecimal.ZERO : pool.divide(BigDecimal.valueOf(participants), 2, RoundingMode.HALF_UP);
    }

    /**
     * Pays each project earned this month (its Execution / Installation tasks completed, or the project
     * completed) from the pool the admin set in Pay rules, split equally among the employees on its team.
     * Each (project, employee) is paid once, ever.
     */
    private BigDecimal addProjectIncentiveLine(Employee employee, SalaryRecord rec, YearMonth ym) {
        BigDecimal pool = settingAmount(K_PROJECT_INCENTIVE);
        if (!lineOn(PayslipSettingsService.PROJECT_INCENTIVE) || pool.signum() <= 0 || employee.getEmail() == null) return BigDecimal.ZERO;
        User u = userRepository.findByEmail(employee.getEmail()).orElse(null);
        if (u == null) return BigDecimal.ZERO;
        List<BigDecimal> shares = new ArrayList<>();
        for (Map.Entry<Long, YearMonth> en : projectIncentiveMonths(u).entrySet()) {
            if (!dueOnPayslip(en.getValue(), ym)) continue;
            Project p = projectRepository.findById(en.getKey()).orElse(null);
            if (p == null || Boolean.TRUE.equals(p.getIsDeleted()) || "CANCELLED".equalsIgnoreCase(p.getStatus())) continue;
            Set<Long> team = projectParticipantUserIds(p.getId());
            if (!team.contains(u.getId())) continue;
            Integer already = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM project_completion_incentives WHERE project_id = ? AND employee_id = ?",
                    Integer.class, p.getId(), employee.getId());
            if (already != null && already > 0) continue;
            BigDecimal share = projectShare(pool, team.size());
            jdbc.update("INSERT INTO project_completion_incentives (project_id, employee_id, salary_record_id, amount) VALUES (?,?,?,?)",
                    p.getId(), employee.getId(), rec.getId(), share);
            shares.add(share);
        }
        return addCountedLine(rec, lineName(PayslipSettingsService.PROJECT_INCENTIVE), "project", shares);
    }

    /**
     * Attendance bonus: paid for a month that meets the shared attendance rule (X days of Y+ hours each, or
     * total hours ÷ X ≥ Y — the same bar as the work incentives). The reward is a flat amount, or "days of
     * pay" when that rule is set.
     */
    private BigDecimal addAttendanceBonusLine(Employee employee, SalaryRecord rec, YearMonth ym) {
        BigDecimal flat = settingAmount(K_ATTENDANCE_BONUS);
        BigDecimal bonusDays = settingAmount(K_ATT_BONUS_DAYS);
        if (!lineOn(PayslipSettingsService.ATTENDANCE_BONUS)) return BigDecimal.ZERO;
        if (flat.signum() <= 0 && bonusDays.signum() <= 0) return BigDecimal.ZERO;
        IncentiveProgress ip = incentiveProgress(employee, ym);
        if (!ip.met()) return BigDecimal.ZERO;
        String why = !ip.enabled() ? "full month"
                : ip.qualifyingDays() + 0.0001 >= ip.minDays()
                        ? ip.qualifyingDays() + " days of " + stripZeros(ip.hoursPerDay()) + "+ hrs"
                        : stripZeros(Math.round(ip.totalHours() * 10) / 10.0) + " total hrs";

        BigDecimal amount = flat;
        String label = lineName(PayslipSettingsService.ATTENDANCE_BONUS) + " — " + why;
        if (bonusDays.signum() > 0) {
            BigDecimal dailyHours = employee.getStandardDailyHours() != null && employee.getStandardDailyHours().signum() > 0
                    ? employee.getStandardDailyHours() : settingAmount(K_DAILY_HOURS);
            if (dailyHours.signum() <= 0) dailyHours = BigDecimal.valueOf(8);
            amount = nz(rec.getHourlyRate()).multiply(dailyHours).multiply(bonusDays).setScale(2, RoundingMode.HALF_UP);
            label += " → " + bonusDays.stripTrailingZeros().toPlainString() + " days' pay";
        }
        if (amount.signum() <= 0) return BigDecimal.ZERO;
        return addFlatLine(rec, label, amount);
    }

    /**
     * Attendance bar for the work incentives, with X = {@code incentive_min_days} and Y = {@code incentive_avg_hours}:
     * open when the employee has X days of at least Y hours each, OR total hours ÷ X reaches Y.
     * Either value 0 switches the bar off (always open).
     */
    /** X = days needed, Y = hours; where the employee stands for the month. {@code enabled=false} ⇒ no check. */
    private record IncentiveProgress(boolean enabled, double minDays, double hoursPerDay,
                                     int qualifyingDays, double totalHours, boolean met) {}

    private IncentiveProgress incentiveProgress(Employee employee, YearMonth ym) {
        double minDays = settingAmount(K_INC_MIN_DAYS).doubleValue();
        double minAvg = settingAmount(K_INC_AVG_HOURS).doubleValue();
        if (minDays <= 0 || minAvg <= 0) return new IncentiveProgress(false, minDays, minAvg, 0, 0, true);
        int qualifying = 0;
        double hours = 0;
        // Hours come from the same session figures the payslip pays from (not the daily summary column,
        // which can be empty for session-based days).
        for (BigDecimal bd : timeService.dailyWorkedHours(employee, ym.atDay(1), ym.atEndOfMonth())) {
            double h = bd.doubleValue();
            hours += h;
            if (h + 0.0001 >= minAvg) qualifying++;
        }
        // Either: X days each with at least Y hours, or total hours ÷ X days reaches Y.
        boolean met = qualifying + 0.0001 >= minDays || hours / minDays + 0.0001 >= minAvg;
        return new IncentiveProgress(true, minDays, minAvg, qualifying, hours, met);
    }

    /**
     * Called when a project is completed: tells each employee on its Execution / Installation team the
     * incentive they have earned now and that it is paid on that month's payslip. Never fails the completion.
     */
    public void notifyProjectIncentive(Project p) {
        try {
            BigDecimal pool = settingAmount(K_PROJECT_INCENTIVE);
            if (!lineOn(PayslipSettingsService.PROJECT_INCENTIVE) || pool.signum() <= 0) return;
            Set<Long> team = projectParticipantUserIds(p.getId());
            if (team.isEmpty()) return;
            BigDecimal share = projectShare(pool, team.size());
            YearMonth ym = p.getActualCompletionDate() != null ? YearMonth.from(p.getActualCompletionDate()) : YearMonth.now();
            String month = ym.getMonth().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) + " " + ym.getYear();
            for (Long uid : team) {
                User u = userRepository.findById(uid).orElse(null);
                if (u == null || u.getEmail() == null) continue;
                Employee e = employeeRepository.findByEmailIgnoreCaseAndIsDeletedFalse(u.getEmail()).orElse(null);
                if (e == null) continue;
                notificationService.dispatch("Project incentive earned",
                        (p.getProjectName() == null ? "Project" : p.getProjectName()) + " is completed — your incentive is "
                                + inr(share) + ", added to your " + month + " payslip.",
                        "SALARY", uid, "/employee/salary");
            }
        } catch (RuntimeException ex) {
            // incentive heads-up is best effort
        }
    }

    private boolean lineOn(String key) {
        PayslipSettingsService.Builtin b = payslipSettings.builtin(key);
        return b == null || b.isEnabled();
    }

    private String lineName(String key) {
        PayslipSettingsService.Builtin b = payslipSettings.builtin(key);
        return b == null || b.getLabel() == null ? key : b.getLabel();
    }

    private static String stripZeros(double v) {
        return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
    }

    /** Flat bonus when the auto-calculated performance score meets the minimum. */
    private BigDecimal addPerformanceBonusLine(Employee employee, SalaryRecord rec) {
        BigDecimal amount = settingAmount(K_PERFORMANCE_BONUS);
        if (!lineOn(PayslipSettingsService.PERFORMANCE_BONUS) || amount.signum() <= 0) return BigDecimal.ZERO;
        Object score = hrService.computePerformance(employee.getId()).get("score");
        if (!(score instanceof Number) || ((Number) score).doubleValue() + 0.0001
                < settingAmount(K_PERFORMANCE_MIN_SCORE).doubleValue()) return BigDecimal.ZERO;
        return addFlatLine(rec, lineName(PayslipSettingsService.PERFORMANCE_BONUS) + " — score " + Math.round(((Number) score).doubleValue()), amount);
    }

    private BigDecimal addFlatLine(SalaryRecord rec, String label, BigDecimal amount) {
        PayslipLineItem item = new PayslipLineItem();
        item.setSalaryRecord(rec);
        item.setCategory("EARNING");
        item.setLabel(label);
        item.setAmount(amount);
        item.setSource("AUTO");
        lineItemRepository.save(item);
        return amount;
    }

    // ============================================================ pay rules (settings)

    private static final String K_DAILY_HOURS = "payroll.default_daily_hours";
    private static final String K_WORKING_DAYS = "payroll.default_working_days";
    private static final String K_PROJECT_INCENTIVE = "payroll.project_incentive_amount";
    private static final String K_ATTENDANCE_BONUS = "payroll.attendance_bonus_amount";
    // Attendance bonus hours tests (0 = that test is off) and the "days of pay" reward (0 = flat amount).
    private static final String K_ATT_BONUS_DAYS = "payroll.attendance_bonus_days";
    private static final String K_INC_MIN_DAYS = "payroll.incentive_min_days";
    private static final String K_INC_AVG_HOURS = "payroll.incentive_avg_hours";
    private static final String K_PERFORMANCE_BONUS = "payroll.performance_bonus_amount";
    private static final String K_PERFORMANCE_MIN_SCORE = "payroll.performance_bonus_min_score";
    private static final String K_REVIEW_REWARD = "google_review_reward_amount";
    private static final String K_LEAD_REWARD = "lead_collected_reward_amount";

    /** API field → setting key, in display order. */
    private static final Map<String, String> RULE_KEYS = new LinkedHashMap<>();
    static {
        RULE_KEYS.put("dailyHours", K_DAILY_HOURS);
        RULE_KEYS.put("workingDays", K_WORKING_DAYS);
        RULE_KEYS.put("projectIncentive", K_PROJECT_INCENTIVE);
        RULE_KEYS.put("leadReward", K_LEAD_REWARD);
        RULE_KEYS.put("reviewReward", K_REVIEW_REWARD);
        RULE_KEYS.put("incentiveMinDays", K_INC_MIN_DAYS);
        RULE_KEYS.put("incentiveAvgHours", K_INC_AVG_HOURS);
        RULE_KEYS.put("attendanceBonus", K_ATTENDANCE_BONUS);
        RULE_KEYS.put("attendanceBonusDays", K_ATT_BONUS_DAYS);
        RULE_KEYS.put("performanceBonus", K_PERFORMANCE_BONUS);
        RULE_KEYS.put("performanceMinScore", K_PERFORMANCE_MIN_SCORE);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getPayRules() {
        Map<String, Object> m = new LinkedHashMap<>();
        RULE_KEYS.forEach((field, key) -> m.put(field, settingAmount(key)));
        return m;
    }

    /** Saves any of the rule fields present in {@code body}; each must be a non-negative number. */
    @Transactional
    public Map<String, Object> savePayRules(Map<String, Object> body) {
        Map<String, BigDecimal> parsed = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : RULE_KEYS.entrySet()) {
            Object raw = body == null ? null : body.get(e.getKey());
            if (raw == null) continue;
            BigDecimal v;
            try { v = new BigDecimal(raw.toString().trim()); }
            catch (NumberFormatException ex) { throw new IllegalArgumentException("'" + e.getKey() + "' must be a number."); }
            if (v.signum() < 0) throw new IllegalArgumentException("'" + e.getKey() + "' can't be negative.");
            parsed.put(e.getKey(), v);
        }
        BigDecimal hrs = parsed.get("dailyHours"), days = parsed.get("workingDays");
        if (hrs != null && (hrs.signum() == 0 || hrs.compareTo(BigDecimal.valueOf(24)) > 0))
            throw new IllegalArgumentException("Standard hours per day must be between 1 and 24.");
        if (days != null && (days.signum() == 0 || days.compareTo(BigDecimal.valueOf(31)) > 0))
            throw new IllegalArgumentException("Working days per month must be between 1 and 31.");
        for (String hrsKey : List.of("incentiveAvgHours")) {
            BigDecimal v = parsed.get(hrsKey);
            if (v != null && v.compareTo(BigDecimal.valueOf(24)) > 0)
                throw new IllegalArgumentException("'" + hrsKey + "' can't be above 24 hours.");
        }
        for (String dayKey : List.of("attendanceBonusDays", "incentiveMinDays")) {
            BigDecimal v = parsed.get(dayKey);
            if (v != null && v.compareTo(BigDecimal.valueOf(31)) > 0)
                throw new IllegalArgumentException("'" + dayKey + "' can't be above 31 days.");
        }
        for (String pct : List.of("performanceMinScore")) {
            BigDecimal v = parsed.get(pct);
            if (v != null && v.compareTo(BigDecimal.valueOf(100)) > 0)
                throw new IllegalArgumentException("'" + pct + "' can't be above 100.");
        }
        parsed.forEach((field, v) -> {
            String key = RULE_KEYS.get(field);
            SiteSetting s = siteSettingRepository.findBySettingKeyAndIsDeletedFalse(key).orElseGet(() -> {
                SiteSetting n = new SiteSetting();
                n.setSettingKey(key);
                n.setGroupName("Payroll");
                n.setLabel(field);
                return n;
            });
            s.setSettingValue(v.stripTrailingZeros().toPlainString());
            siteSettingRepository.save(s);
        });
        return getPayRules();
    }

    /** Adds an AUTO earning line like "Leads collected — 12 × ₹50" (or "— 3 reviews" if amounts differ). */
    private BigDecimal addCountedLine(SalaryRecord rec, String title, String noun, List<BigDecimal> amounts) {
        if (amounts.isEmpty()) return BigDecimal.ZERO;
        BigDecimal total = amounts.stream().map(PayrollService::nz).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.signum() <= 0) return BigDecimal.ZERO;
        int n = amounts.size();
        boolean same = amounts.stream().map(a -> nz(a).stripTrailingZeros()).distinct().count() == 1;
        PayslipLineItem item = new PayslipLineItem();
        item.setSalaryRecord(rec);
        item.setCategory("EARNING");
        item.setLabel(title + " — " + (same ? n + " × " + inr(amounts.get(0)) : n + " " + noun + (n == 1 ? "" : "s")));
        item.setAmount(total);
        item.setSource("AUTO");
        lineItemRepository.save(item);
        return total;
    }

    private BigDecimal settingAmount(String key) {
        return siteSettingRepository.findBySettingKeyAndIsDeletedFalse(key)
                .map(SiteSetting::getSettingValue)
                .filter(v -> v != null && !v.isBlank())
                .map(v -> { try { return new BigDecimal(v.trim()); } catch (NumberFormatException ex) { return BigDecimal.ZERO; } })
                .orElse(BigDecimal.ZERO);
    }

    /**
     * Generate payslips for many employees in one go. {@code choices} maps employeeId → basis; an empty
     * map means every payroll-enabled employee on their usual basis. Anyone already generated, or with
     * neither a salary nor a rate, is skipped — running again only fills in whoever was missed.
     */
    @Transactional
    public Map<String, Object> generatePayslips(int month, int year, Map<Long, String> choices) {
        YearMonth ym = YearMonth.of(year, month);
        int done = 0, skipped = 0;
        List<String> errors = new ArrayList<>();
        for (Employee e : employeeRepository.findByPayrollEnabledTrueAndIsDeletedFalse()) {
            if (choices != null && !choices.isEmpty() && !choices.containsKey(e.getId())) continue;
            if (salaryRepository.findByEmployeeIdAndMonthAndYear(e.getId(), month, year).isPresent()) {
                skipped++;
                continue;
            }
            PayCalc c = calculate(e, ym);
            String b = choices == null ? null : choices.get(e.getId());
            b = b == null || b.isBlank() ? defaultBasis(e, c) : b.trim().toUpperCase();
            if (b == null || !c.canPay(b)) {
                skipped++;
                continue;
            }
            try {
                generatePayslip(e.getId(), month, year, b);
                done++;
            } catch (Exception ex) {
                errors.add(e.getId() + ": " + ex.getMessage());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("generated", done);
        out.put("skipped", skipped);
        out.put("errors", errors);
        return out;
    }

    /**
     * Deletes an unpaid payslip and undoes everything generating it did, so the month can be generated
     * again from scratch: absorbed bonuses go back to APPROVED, applied deductions and employee requests
     * back to APPROVED, advance/loan recoveries are added back to their balances, and leads paid as
     * "Leads collected" become payable again. A PAID payslip can't be deleted.
     */
    @Transactional
    public void deletePayslip(Long salaryRecordId) {
        SalaryRecord rec = salaryRepository.findById(salaryRecordId)
                .orElseThrow(() -> new ResourceNotFoundException("Payslip not found: " + salaryRecordId));
        if ("PAID".equalsIgnoreCase(rec.getStatus())) {
            throw new IllegalStateException("This payslip is already paid, so it can't be deleted.");
        }
        Long id = rec.getId();

        for (EmployeeBonus bo : bonusRepository.findByPaidSalaryRecordId(id)) {
            bo.setStatus("APPROVED");
            bo.setPaidAt(null);
            bo.setPaidSalaryRecordId(null);
            bonusRepository.save(bo);
        }
        for (EmployeeDeduction dd : deductionRepository.findByAppliedSalaryRecordId(id)) {
            dd.setStatus("APPROVED");
            dd.setAppliedSalaryRecordId(null);
            deductionRepository.save(dd);
        }
        for (com.arudra.crm.entity.PayrollRequest r : payrollRequestRepository.findByAppliedSalaryRecordId(id)) {
            r.setStatus("APPROVED");
            r.setAppliedSalaryRecordId(null);
            payrollRequestRepository.save(r);
        }
        reverseRecoveries(id); // put each recovery back on the advance / loan it paid down
        for (Lead l : leadRepository.findByLeadRewardSalaryRecordId(id)) {
            l.setLeadRewardSalaryRecordId(null);
            leadRepository.save(l);
        }
        jdbc.update("DELETE FROM project_completion_incentives WHERE salary_record_id = ?", id);
        jdbc.update("DELETE FROM lead_reward_shares WHERE salary_record_id = ?", id);
        lineItemRepository.deleteAll(lineItemRepository.findBySalaryRecordId(id));
        salaryRepository.delete(rec);
        salaryRepository.flush();
    }

    /**
     * Deletes an unpaid payslip (undoing its effects) and generates the month again from current
     * attendance, bonuses, deductions, recoveries and leads. {@code basis} null keeps the payslip's own.
     * Any manual edits on the old payslip are discarded.
     */
    @Transactional
    public SalaryRecord regeneratePayslip(Long salaryRecordId, String basis) {
        SalaryRecord rec = salaryRepository.findById(salaryRecordId)
                .orElseThrow(() -> new ResourceNotFoundException("Payslip not found: " + salaryRecordId));
        Long employeeId = rec.getEmployee().getId();
        int month = rec.getMonth(), year = rec.getYear();
        String b = basis == null || basis.isBlank() ? rec.getPayType() : basis;
        deletePayslip(salaryRecordId);
        return generatePayslip(employeeId, month, year, b);
    }

    /** HR approves a generated payslip (PENDING → APPROVED) before it can be marked paid. */
    @Transactional
    public SalaryRecord approvePayroll(Long salaryRecordId, User approver) {
        SalaryRecord rec = salaryRepository.findById(salaryRecordId)
                .orElseThrow(() -> new ResourceNotFoundException("Salary record not found: " + salaryRecordId));
        if ("PAID".equals(rec.getStatus())) {
            throw new IllegalStateException("This payslip is already paid.");
        }
        rec.setStatus("APPROVED");
        rec.setApprovedBy(approver);
        rec.setApprovedAt(LocalDateTime.now());
        SalaryRecord saved = salaryRepository.save(rec);
        notifyEmployeePayslip(saved, "APPROVED");
        celebrations.payslipIncentives(saved);
        return saved;
    }

    @Transactional
    public SalaryRecord markPaid(Long salaryRecordId) {
        SalaryRecord rec = salaryRepository.findById(salaryRecordId)
                .orElseThrow(() -> new ResourceNotFoundException("Salary record not found: " + salaryRecordId));
        rec.setStatus("PAID");
        rec.setPaymentDate(LocalDate.now());
        SalaryRecord saved = salaryRepository.save(rec);
        celebrations.payslipIncentives(saved);
        celebrations.salaryPaid(saved);
        // Notify the employee (via their own login, resolved by email) that they've been paid.
        if (saved.getEmployee() != null && saved.getEmployee().getEmail() != null) {
            userRepository.findByEmail(saved.getEmployee().getEmail()).ifPresent(u ->
                    notificationService.dispatch("Salary Paid",
                            "Your salary for " + saved.getMonth() + "/" + saved.getYear() + " has been paid"
                                    + (saved.getNetSalary() != null ? " (₹" + saved.getNetSalary() + ")" : "") + ".",
                            "SALARY", u.getId(), "/employee/salary"));
        }
        return saved;
    }

    public Map<String, Object> getPayslip(Long salaryRecordId) {
        SalaryRecord rec = salaryRepository.findById(salaryRecordId)
                .orElseThrow(() -> new ResourceNotFoundException("Salary record not found: " + salaryRecordId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("record", rec);
        out.put("recoveries", recoveryRepository.findBySalaryRecordId(salaryRecordId));
        rec.setLineItems(lineItemRepository.findBySalaryRecordIdAndIsDeletedFalseOrderByIdAsc(salaryRecordId));
        out.put("workStats", employeeWorkStats(rec.getEmployee() != null ? rec.getEmployee().getId() : null));
        return out;
    }

    /**
     * How much this employee has actually delivered: number of tasks they completed, and the number of
     * distinct projects they finished at least one task on (project status irrelevant — the chosen
     * definition). Employees are linked to their login (which owns TaskAssignments) by email.
     */
    public Map<String, Object> employeeWorkStats(Long employeeId) {
        Map<String, Object> m = new LinkedHashMap<>();
        long tasksDone = 0, projectsDone = 0;
        Employee employee = employeeId == null ? null : employeeRepository.findById(employeeId).orElse(null);
        User user = employee != null && employee.getEmail() != null
                ? userRepository.findByEmail(employee.getEmail()).orElse(null) : null;
        if (user != null) {
            java.util.Set<Long> doneTasks = new java.util.HashSet<>();
            java.util.Set<Long> doneProjects = new java.util.HashSet<>();
            for (com.arudra.crm.entity.TaskAssignment a : taskAssignmentRepository.findByEmployeeId(user.getId())) {
                if (!"COMPLETED".equals(a.getStatus())) continue;
                com.arudra.crm.entity.Task t = a.getTask();
                if (t == null) continue;
                doneTasks.add(t.getId());
                if (t.getProject() != null) doneProjects.add(t.getProject().getId());
            }
            tasksDone = doneTasks.size();
            projectsDone = doneProjects.size();
        }
        m.put("tasksDone", tasksDone);
        m.put("projectsDone", projectsDone);
        return m;
    }

    public List<SalaryRecord> getRegister(int month, int year) {
        return salaryRepository.findByMonthAndYearOrderByIdDesc(month, year);
    }

    /**
     * Per-day attendance sheet for one employee in a month: for each day worked, the check-in/out,
     * attendance-clocked worked & overtime hours, that day's earnings, and the real time logged against
     * TASKS (from {@link TaskTimeLog}, keyed by the employee's login, resolved by email). Merges the two
     * sources by date so a day shows both what the clock captured and what was tracked on tasks.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> employeeDailyLog(Long employeeId, int month, int year) {
        Employee e = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found: " + employeeId));
        YearMonth ym = YearMonth.of(year, month);
        LocalDate from = ym.atDay(1), to = ym.atEndOfMonth();

        // Always derive an hourly rate so every day carries an hourly-basis earning — the same data then
        // pays either way. Hourly staff use their explicit rate; monthly staff get a rate derived from
        // their monthly gross ÷ (standard daily hours × standard working days).
        BigDecimal effRate = nz(e.getHourlyRate());
        String rateSource = effRate.signum() > 0 ? "EXPLICIT" : "NONE";
        if (effRate.signum() <= 0) {
            BigDecimal monthlyGross = nz(e.getBaseSalary());
            BigDecimal stdDaily = stdDailyHours(e);
            BigDecimal denom = stdDaily.multiply(BigDecimal.valueOf(workingDays(e)));
            if (monthlyGross.signum() > 0 && denom.signum() > 0) {
                effRate = monthlyGross.divide(denom, 2, RoundingMode.HALF_UP);
                rateSource = "DERIVED";
            }
        }
        BigDecimal otRate = e.getOvertimeRate() != null && e.getOvertimeRate().signum() > 0
                ? e.getOvertimeRate()
                : effRate.multiply(e.getOvertimeMultiplier() != null && e.getOvertimeMultiplier().signum() > 0
                        ? e.getOvertimeMultiplier() : new BigDecimal("1.5"));

        // Real task time per day, broken down per task (via the linked login).
        // taskByDate: date -> (taskId -> [workMin, otMin]); taskMeta: taskId -> {taskName, projectName}.
        Map<LocalDate, Map<Long, long[]>> taskByDate = new HashMap<>();
        Map<Long, String[]> taskMeta = new HashMap<>();
        User user = e.getEmail() != null ? userRepository.findByEmail(e.getEmail()).orElse(null) : null;
        if (user != null) {
            for (TaskTimeLog l : taskTimeLogRepository
                    .findByEmployeeIdAndWorkDateBetweenOrderByWorkDateDescIdDesc(user.getId(), from, to)) {
                if (l.getWorkDate() == null) continue;
                Task t = l.getTask();
                Long tid = t != null ? t.getId() : -1L;
                taskMeta.computeIfAbsent(tid, k -> new String[]{
                        t != null ? t.getTaskName() : "Task",
                        t != null && t.getProject() != null ? t.getProject().getProjectName() : null });
                long[] agg = taskByDate.computeIfAbsent(l.getWorkDate(), k -> new HashMap<>())
                        .computeIfAbsent(tid, k -> new long[2]);
                agg[0] += l.getWorkingTimeMinutes() == null ? 0 : l.getWorkingTimeMinutes();
                agg[1] += l.getOvertimeMinutes() == null ? 0 : l.getOvertimeMinutes();
            }
        }

        // Union of dates from attendance + task logs, newest first.
        Map<LocalDate, Attendance> attMap = new HashMap<>();
        Set<LocalDate> dates = new TreeSet<>(Comparator.reverseOrder());
        for (Attendance a : attendanceRepository.findByEmployeeIdAndDateBetween(employeeId, from, to)) {
            attMap.put(a.getDate(), a);
            dates.add(a.getDate());
        }
        dates.addAll(taskByDate.keySet());

        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal totWorked = BigDecimal.ZERO, totOt = BigDecimal.ZERO, totEarn = BigDecimal.ZERO;
        long totTaskMin = 0;
        for (LocalDate day : dates) {
            Attendance a = attMap.get(day);
            BigDecimal worked = a != null ? nz(a.getWorkedHours()) : BigDecimal.ZERO;
            BigDecimal ot = a != null ? nz(a.getOvertimeHours()) : BigDecimal.ZERO;
            // Hourly staff carry an exact stored day-earning; for anyone else (monthly), compute it on the
            // hourly basis from worked hours × the derived rate so the day still shows an earning.
            BigDecimal earn = a != null ? nz(a.getDayEarnings()) : BigDecimal.ZERO;
            if (earn.signum() <= 0 && effRate.signum() > 0 && worked.signum() > 0) {
                BigDecimal reg = worked.subtract(ot).max(BigDecimal.ZERO);
                earn = reg.multiply(effRate).add(ot.multiply(otRate)).setScale(2, RoundingMode.HALF_UP);
            }

            // Per-task breakdown for the day, biggest first.
            long dayTaskMin = 0;
            List<Map<String, Object>> taskList = new ArrayList<>();
            for (Map.Entry<Long, long[]> te : taskByDate.getOrDefault(day, Map.of()).entrySet()) {
                long[] agg = te.getValue();
                dayTaskMin += agg[0];
                String[] meta = taskMeta.get(te.getKey());
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("taskId", te.getKey());
                tm.put("taskName", meta != null ? meta[0] : "Task");
                tm.put("project", meta != null ? meta[1] : null);
                tm.put("minutes", agg[0]);
                tm.put("hours", BigDecimal.valueOf(agg[0]).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP));
                taskList.add(tm);
            }
            taskList.sort((x, y) -> Long.compare((long) y.get("minutes"), (long) x.get("minutes")));

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", day);
            row.put("status", a != null ? a.getStatus() : "—");
            row.put("checkIn", a != null ? a.getCheckInTime() : null);
            row.put("checkOut", a != null ? a.getCheckOutTime() : null);
            row.put("workedHours", worked);
            row.put("overtimeHours", ot);
            row.put("dayEarnings", earn);
            row.put("taskMinutes", dayTaskMin);
            row.put("taskHours", BigDecimal.valueOf(dayTaskMin).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP));
            row.put("tasks", taskList);
            rows.add(row);

            totWorked = totWorked.add(worked);
            totOt = totOt.add(ot);
            totEarn = totEarn.add(earn);
            totTaskMin += dayTaskMin;
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("month", month);
        out.put("year", year);
        out.put("rows", rows);
        out.put("totalWorkedHours", totWorked.setScale(2, RoundingMode.HALF_UP));
        out.put("totalOvertimeHours", totOt.setScale(2, RoundingMode.HALF_UP));
        out.put("totalEarnings", totEarn.setScale(2, RoundingMode.HALF_UP));
        out.put("totalTaskHours", BigDecimal.valueOf(totTaskMin).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP));
        out.put("daysWorked", rows.size());
        out.put("effectiveHourlyRate", effRate.setScale(2, RoundingMode.HALF_UP));
        out.put("rateSource", rateSource); // EXPLICIT (hourly staff) | DERIVED (from monthly salary) | NONE
        return out;
    }

    /**
     * Workforce cash-flow for a month: what was actually PAID OUT by category (salaries, advances, loans,
     * direct bonuses, contractor payments) versus what is currently OWED (unpaid payslips, advance & loan
     * balances, contractor outstanding & overdue). Bonuses absorbed into a payslip are excluded from the
     * bonus line to avoid double-counting the salary net.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> cashflow(int month, int year) {
        YearMonth ym = YearMonth.of(year, month);
        LocalDate from = ym.atDay(1), to = ym.atEndOfMonth();
        LocalDateTime fromDt = from.atStartOfDay(), toDt = to.atTime(23, 59, 59);

        // ---- Paid out in the period (with the detail records for the list) ----
        List<SalaryRecord> paidSalaries = salaryRepository.findByStatusAndPaymentDateBetween("PAID", from, to);
        List<ContractorPayment> conPayments = paymentRepository.findByStatusAndPaymentDateBetween("PAID", from, to);
        List<EmployeeAdvance> advList = advanceRepository
                .findByAdvanceDateBetweenAndStatusNotInOrderByAdvanceDateDesc(from, to, List.of("PENDING", "REJECTED"));
        List<EmployeeLoan> loanList = loanRepository.findByDisbursedDateBetweenOrderByDisbursedDateDesc(from, to);
        List<EmployeeBonus> bonusList = bonusRepository.findDirectPaidBetween(fromDt, toDt);

        BigDecimal salaries = BigDecimal.ZERO;
        for (SalaryRecord r : paidSalaries) salaries = salaries.add(nz(r.getNetSalary()));
        BigDecimal contractors = BigDecimal.ZERO;
        for (ContractorPayment p : conPayments) contractors = contractors.add(nz(p.getAmount()));
        BigDecimal advances = BigDecimal.ZERO;
        for (EmployeeAdvance a : advList) advances = advances.add(nz(a.getAmount()));
        BigDecimal loans = BigDecimal.ZERO;
        for (EmployeeLoan l : loanList) loans = loans.add(nz(l.getPrincipal()));
        BigDecimal bonuses = BigDecimal.ZERO;
        for (EmployeeBonus b : bonusList) bonuses = bonuses.add(nz(b.getAmount()));
        BigDecimal totalPaid = salaries.add(advances).add(loans).add(bonuses).add(contractors);

        Map<String, Object> paid = new LinkedHashMap<>();
        paid.put("salaries", salaries);
        paid.put("advances", advances);
        paid.put("loans", loans);
        paid.put("bonuses", bonuses);
        paid.put("contractors", contractors);
        paid.put("total", totalPaid);

        // ---- Money IN this period — advance/loan recovered from the salaries paid this month ----
        BigDecimal advRecovered = BigDecimal.ZERO, loanRecovered = BigDecimal.ZERO;
        for (SalaryRecord r : paidSalaries) {
            advRecovered = advRecovered.add(nz(r.getAdvanceRecovery()));
            loanRecovered = loanRecovered.add(nz(r.getLoanRecovery()));
        }
        Map<String, Object> moneyIn = new LinkedHashMap<>();
        moneyIn.put("advanceRecovery", advRecovered);
        moneyIn.put("loanRecovery", loanRecovered);
        moneyIn.put("total", advRecovered.add(loanRecovered));

        // ---- Owed, scoped to the selected month (anchored to when each item was booked) ----
        BigDecimal salaryDue = nz(salaryRepository.sumNetByMonthYearAndStatus(month, year, "PENDING"))
                .add(nz(salaryRepository.sumNetByMonthYearAndStatus(month, year, "APPROVED")));
        BigDecimal advOut = nz(advanceRepository.sumBalanceGivenBetween(from, to));      // advances given this month, still owed
        BigDecimal loanOut = nz(loanRepository.sumBalanceDisbursedBetween(from, to));    // loans disbursed this month, still owed
        BigDecimal conOut = nz(billRepository.sumOutstandingBetween(from, to));          // bills dated this month, still unpaid
        BigDecimal totalOwed = salaryDue.add(advOut).add(loanOut).add(conOut);

        Map<String, Object> owed = new LinkedHashMap<>();
        owed.put("salaryDue", salaryDue);
        owed.put("advancesOutstanding", advOut);
        owed.put("loansOutstanding", loanOut);
        owed.put("contractorOutstanding", conOut);
        owed.put("total", totalOwed);

        // ---- Detail list: one row per payment made in the period ----
        List<Map<String, Object>> txns = new ArrayList<>();
        for (SalaryRecord r : paidSalaries)
            txns.add(txn(r.getPaymentDate(), "SALARY", "EMPLOYEE",
                    r.getEmployee() != null ? r.getEmployee().getId() : null, empFullName(r.getEmployee()),
                    nz(r.getNetSalary()), r.getPayslipNumber()));
        for (EmployeeAdvance a : advList)
            txns.add(txn(a.getAdvanceDate(), "ADVANCE", "EMPLOYEE",
                    a.getEmployee() != null ? a.getEmployee().getId() : null, empFullName(a.getEmployee()),
                    nz(a.getAmount()), a.getReason()));
        for (EmployeeLoan l : loanList)
            txns.add(txn(l.getDisbursedDate(), "LOAN", "EMPLOYEE",
                    l.getEmployee() != null ? l.getEmployee().getId() : null, empFullName(l.getEmployee()),
                    nz(l.getPrincipal()), "Loan disbursed"));
        for (EmployeeBonus b : bonusList)
            txns.add(txn(b.getPaidAt() != null ? b.getPaidAt().toLocalDate() : null, "BONUS", "EMPLOYEE",
                    b.getEmployee() != null ? b.getEmployee().getId() : null, empFullName(b.getEmployee()),
                    nz(b.getAmount()), b.getReason()));
        for (ContractorPayment p : conPayments)
            txns.add(txn(p.getPaymentDate(), "CONTRACTOR", "CONTRACTOR",
                    p.getContractor() != null ? p.getContractor().getId() : null, conName(p.getContractor()),
                    nz(p.getAmount()), p.getPaymentType()));
        txns.sort((x, y) -> {
            LocalDate dx = (LocalDate) x.get("date"), dy = (LocalDate) y.get("date");
            if (dx == null && dy == null) return 0;
            if (dx == null) return 1;
            if (dy == null) return -1;
            return dy.compareTo(dx);
        });

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("month", month);
        out.put("year", year);
        out.put("paid", paid);
        out.put("moneyIn", moneyIn);
        out.put("owed", owed);
        out.put("transactions", txns);
        return out;
    }

    private static Map<String, Object> txn(LocalDate date, String category, String partyType,
                                           Long partyId, String party, BigDecimal amount, String reference) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("date", date);
        m.put("category", category);
        m.put("partyType", partyType);
        m.put("partyId", partyId);
        m.put("party", party);
        m.put("amount", amount);
        m.put("reference", reference);
        return m;
    }

    private static String empFullName(Employee e) {
        if (e == null) return "Employee";
        String n = ((e.getFirstName() == null ? "" : e.getFirstName()) + " "
                + (e.getLastName() == null ? "" : e.getLastName())).trim();
        return n.isEmpty() ? "Employee" : n;
    }

    private static String conName(Contractor c) {
        if (c == null) return "Contractor";
        return c.getName() != null ? c.getName() : (c.getCompanyName() != null ? c.getCompanyName() : "Contractor");
    }

    // ============================================================ unified pay run (employees + contractors)

    /**
     * One pay-run view listing every employee AND every contractor for a period, as {@link PayrollLine}s.
     * Read-only merge — it does not compute or persist money, it assembles rows from the two existing
     * engines. Employees come from their {@code SalaryRecord}s for the month; contractors are folded from
     * the bill/ledger engine under <b>Option B</b>: a contractor with an open balance shows on every period,
     * and the period columns reflect only what was billed within it. Contractor rows are never given an
     * inline pay action — their bills carry a multi-step approval ladder — only a deep-link hint.
     */
    @Transactional(readOnly = true)
    public List<PayrollLine> unifiedRegister(int month, int year) {
        List<PayrollLine> lines = new ArrayList<>();
        for (SalaryRecord r : salaryRepository.findByMonthAndYearOrderByIdDesc(month, year)) {
            lines.add(employeeLine(r, month, year));
        }
        lines.addAll(contractorLines(month, year));
        return lines;
    }

    /** Combined counts + payout totals across both groups for the period — powers the pay-run header. */
    @Transactional(readOnly = true)
    public Map<String, Object> payrollSummary(int month, int year) {
        List<PayrollLine> lines = unifiedRegister(month, year);
        int employees = 0, contractors = 0, toApprove = 0, toPay = 0, paid = 0;
        BigDecimal employeeNet = BigDecimal.ZERO, contractorOutstanding = BigDecimal.ZERO;
        for (PayrollLine l : lines) {
            if ("EMPLOYEE".equals(l.getResourceType())) {
                employees++;
                employeeNet = employeeNet.add(nz(l.getPayable()));
                switch (nzs(l.getStatus())) {
                    case "PENDING" -> toApprove++;
                    case "APPROVED" -> toPay++;
                    case "PAID" -> paid++;
                    default -> { }
                }
            } else {
                contractors++;
                contractorOutstanding = contractorOutstanding.add(nz(l.getOutstanding()));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("month", month);
        out.put("year", year);
        out.put("totalPeople", lines.size());
        out.put("employees", employees);
        out.put("contractors", contractors);
        out.put("toApprove", toApprove);
        out.put("toPay", toPay);
        out.put("paid", paid);
        out.put("employeeNetPayout", employeeNet);
        out.put("contractorOutstanding", contractorOutstanding);
        out.put("combinedPayout", employeeNet.add(contractorOutstanding));
        return out;
    }

    private PayrollLine employeeLine(SalaryRecord r, int month, int year) {
        PayrollLine l = new PayrollLine();
        l.setResourceType("EMPLOYEE");
        Employee e = r.getEmployee();
        l.setPersonId(e != null ? e.getId() : null);
        l.setName(e != null ? (nzs(e.getFirstName()) + " " + nzs(e.getLastName())).trim() : "Employee");
        l.setCode(e != null ? e.getEmployeeCode() : null);
        boolean hourly = "HOURLY".equalsIgnoreCase(r.getPayType());
        l.setPayModel(hourly ? "HOURLY" : "MONTHLY");
        // Hours-based payslips (both bases) show hours; legacy fixed-salary payslips show days.
        boolean hoursBased = hourly || nz(r.getWorkedHours()).signum() > 0 || r.getStandardHours() != null;
        l.setBasisLabel(hoursBased
                ? r.getAttendanceDays() + "d · " + compact(r.getWorkedHours()) + "h"
                        + (nz(r.getOvertimeHours()).signum() > 0 ? " · " + compact(r.getOvertimeHours()) + " OT" : "")
                : compact(r.getPaidDays() != null ? r.getPaidDays() : r.getWorkingDays()) + " days");
        l.setGross(r.getGrossEarnings());
        l.setDeductions(r.getTotalDeductions());
        l.setPayable(r.getNetSalary());
        l.setStatus(r.getStatus());
        l.setRecordId(r.getId());
        l.setActionHint("PENDING".equals(r.getStatus()) ? "APPROVE"
                : "APPROVED".equals(r.getStatus()) ? "PAY" : "VIEW");
        l.setMonth(month);
        l.setYear(year);
        return l;
    }

    /** Fold the contractor bill/ledger engine into one line per contractor (Option B). */
    private List<PayrollLine> contractorLines(int month, int year) {
        YearMonth ym = YearMonth.of(year, month);
        LocalDate from = ym.atDay(1), to = ym.atEndOfMonth();

        // Group every live, non-draft bill by its contractor (DRAFT/REJECTED/CANCELLED don't owe money).
        Map<Long, List<ContractorBill>> byContractor = new LinkedHashMap<>();
        Map<Long, Contractor> contractors = new LinkedHashMap<>();
        for (ContractorBill b : billRepository.findAll()) {
            if (Boolean.TRUE.equals(b.getIsDeleted())) continue;
            String st = b.getStatus();
            if ("REJECTED".equals(st) || "CANCELLED".equals(st) || "DRAFT".equals(st)) continue;
            Contractor c = b.getContractor();
            if (c == null) continue;
            byContractor.computeIfAbsent(c.getId(), k -> new ArrayList<>()).add(b);
            contractors.putIfAbsent(c.getId(), c);
        }

        List<PayrollLine> lines = new ArrayList<>();
        for (Map.Entry<Long, List<ContractorBill>> entry : byContractor.entrySet()) {
            BigDecimal outstanding = BigDecimal.ZERO, periodGross = BigDecimal.ZERO, periodRetention = BigDecimal.ZERO;
            BigDecimal billedTotal = BigDecimal.ZERO, paidToDate = BigDecimal.ZERO;
            int periodBills = 0;
            boolean anyPayable = false;
            for (ContractorBill b : entry.getValue()) {
                outstanding = outstanding.add(nz(b.getBalanceAmount()));
                billedTotal = billedTotal.add(nz(b.getNetAmount()));
                paidToDate = paidToDate.add(nz(b.getPaidAmount()));
                boolean inPeriod = b.getBillDate() != null
                        && !b.getBillDate().isBefore(from) && !b.getBillDate().isAfter(to);
                if (inPeriod) {
                    periodGross = periodGross.add(nz(b.getNetAmount()));
                    periodRetention = periodRetention.add(nz(b.getRetentionAmount()));
                    periodBills++;
                }
                if (("FINANCE_APPROVED".equals(b.getStatus()) || "PARTIALLY_PAID".equals(b.getStatus()))
                        && nz(b.getBalanceAmount()).signum() > 0) anyPayable = true;
            }

            // Option B: include a contractor whenever money is owed, or there was activity this period.
            if (outstanding.signum() <= 0 && periodBills == 0) continue;

            Contractor c = contractors.get(entry.getKey());
            PayrollLine l = new PayrollLine();
            l.setResourceType("CONTRACTOR");
            l.setPersonId(c.getId());
            l.setName(c.getName() != null ? c.getName() : c.getCompanyName());
            l.setCode(c.getContractorCode());
            l.setPayModel("CONTRACT");
            l.setBasisLabel(periodBills > 0
                    ? periodBills + (periodBills == 1 ? " bill this period" : " bills this period")
                    : "running balance");
            l.setGross(periodBills > 0 ? periodGross : null);
            l.setDeductions(periodBills > 0 && periodRetention.signum() > 0 ? periodRetention : null);
            l.setPayable(outstanding.signum() > 0 ? outstanding : periodGross);
            l.setOutstanding(outstanding);
            l.setBilledTotal(billedTotal);
            l.setPaidToDate(paidToDate);
            if (outstanding.signum() <= 0) { l.setStatus("PAID"); l.setActionHint("LEDGER"); }
            else if (anyPayable) { l.setStatus("DUE"); l.setActionHint("OPEN_BILL"); }
            else { l.setStatus("PENDING"); l.setActionHint("OPEN_BILL"); }
            l.setMonth(month);
            l.setYear(year);
            lines.add(l);
        }
        lines.sort((a, b) -> nz(b.getPayable()).compareTo(nz(a.getPayable())));
        return lines;
    }

    /** Compact a BigDecimal for a label ("8", "8.5"), avoiding the stripTrailingZeros zero quirk. */
    private static String compact(BigDecimal v) {
        if (v == null || v.signum() == 0) return "0";
        return v.stripTrailingZeros().toPlainString();
    }

    public List<SalaryRecord> historyForEmployee(Long employeeId) {
        return salaryRepository.findByEmployeeIdOrderByYearDescMonthDesc(employeeId);
    }

    // ============================================================ employee bonuses
    private static final List<String> BONUS_TYPES =
            List.of("PROJECT_COMPLETION", "QUALITY", "PERFORMANCE", "TARGET_ACHIEVEMENT",
                    "FESTIVAL", "ATTENDANCE", "MANUAL", "INCENTIVE", "OTHER");

    /** Admin awards a bonus to an employee (project-completion / performance / other). Starts PENDING. */
    @Transactional
    public EmployeeBonus awardBonus(Long employeeId, EmployeeBonus payload, User awardedBy) {
        EmployeeBonus bonus = buildBonus(employeeId, payload);
        bonus.setStatus("PENDING");
        bonus.setAwardedBy(awardedBy);
        EmployeeBonus saved = bonusRepository.save(bonus);
        notifyEmployeeUser(bonus.getEmployee(), "Bonus Awarded",
                "A " + prettyType(saved.getBonusType()) + " bonus of " + inr(saved.getAmount()) + " has been added to your account (pending approval).");
        return saved;
    }

    /**
     * A Project Manager recommends a bonus for an employee. Starts RECOMMENDED, awaiting HR review;
     * {@link #approveBonus} moves it to APPROVED so a payroll run can absorb it.
     */
    @Transactional
    public EmployeeBonus recommendBonus(Long employeeId, EmployeeBonus payload, User recommender) {
        EmployeeBonus bonus = buildBonus(employeeId, payload);
        bonus.setStatus("RECOMMENDED");
        bonus.setRecommendedBy(recommender);
        EmployeeBonus saved = bonusRepository.save(bonus);
        notifyEmployeeUser(bonus.getEmployee(), "Bonus Recommended",
                "A " + prettyType(saved.getBonusType()) + " bonus of " + inr(saved.getAmount())
                        + " has been recommended for you (awaiting HR approval).");
        return saved;
    }

    /** Shared bonus builder used by both {@link #awardBonus} and {@link #recommendBonus}. */
    private EmployeeBonus buildBonus(Long employeeId, EmployeeBonus payload) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found: " + employeeId));
        if (payload.getAmount() == null || payload.getAmount().signum() <= 0) {
            throw new IllegalArgumentException("Bonus amount must be greater than zero");
        }
        String type = payload.getBonusType() == null ? "OTHER" : payload.getBonusType().toUpperCase();
        if (!BONUS_TYPES.contains(type)) {
            throw new IllegalArgumentException("Unknown bonus type: " + type);
        }
        EmployeeBonus bonus = new EmployeeBonus();
        bonus.setEmployee(employee);
        bonus.setBonusType(type);
        bonus.setAmount(payload.getAmount());
        bonus.setReason(payload.getReason());
        bonus.setAwardDate(payload.getAwardDate() != null ? payload.getAwardDate() : LocalDate.now());
        if (payload.getProject() != null && payload.getProject().getId() != null) {
            bonus.setProject(projectRepository.findById(payload.getProject().getId()).orElse(null));
        }
        return bonus;
    }

    public List<EmployeeBonus> bonusesForEmployee(Long employeeId) {
        return bonusRepository.findByEmployeeIdAndIsDeletedFalseOrderByIdDesc(employeeId);
    }

    public List<EmployeeBonus> allBonuses(String status) {
        return (status == null || status.isBlank())
                ? bonusRepository.findByIsDeletedFalseOrderByIdDesc()
                : bonusRepository.findByStatusAndIsDeletedFalseOrderByIdDesc(status.toUpperCase());
    }

    @Transactional
    public EmployeeBonus approveBonus(Long id, User approver) {
        EmployeeBonus bonus = getBonus(id);
        if (!"PENDING".equals(bonus.getStatus()) && !"RECOMMENDED".equals(bonus.getStatus())) {
            throw new IllegalStateException("Only a PENDING or RECOMMENDED bonus can be approved");
        }
        bonus.setStatus("APPROVED");
        bonus.setApprovedBy(approver);
        bonus.setDecidedAt(LocalDateTime.now());
        EmployeeBonus saved = bonusRepository.save(bonus);
        notifyEmployeeUser(bonus.getEmployee(), "Bonus Approved",
                "Your " + prettyType(bonus.getBonusType()) + " bonus of " + inr(bonus.getAmount()) + " has been approved.");
        celebrateBonus(saved);
        return saved;
    }

    @Transactional
    public EmployeeBonus markBonusPaid(Long id) {
        EmployeeBonus bonus = getBonus(id);
        if ("PAID".equals(bonus.getStatus())) {
            return bonus;
        }
        if ("PENDING".equals(bonus.getStatus())) {
            bonus.setDecidedAt(LocalDateTime.now());
        }
        bonus.setStatus("PAID");
        bonus.setPaidAt(LocalDateTime.now());
        EmployeeBonus saved = bonusRepository.save(bonus);
        notifyEmployeeUser(bonus.getEmployee(), "Bonus Paid",
                "Your " + prettyType(bonus.getBonusType()) + " bonus of " + inr(bonus.getAmount()) + " has been paid.");
        celebrateBonus(saved); // no-op if it was already celebrated when approved
        return saved;
    }

    private void celebrateBonus(EmployeeBonus b) {
        celebrations.give(b.getEmployee(), EmployeeCelebrationService.BONUS, "BONUS", b.getId(),
                prettyType(b.getBonusType()) + " bonus", nz(b.getAmount()), b.getReason());
    }



    /** Totals for one employee's account view. */
    public Map<String, Object> bonusSummary(Long employeeId) {
        List<EmployeeBonus> list = bonusesForEmployee(employeeId);
        BigDecimal paid = BigDecimal.ZERO, approved = BigDecimal.ZERO, pending = BigDecimal.ZERO;
        for (EmployeeBonus b : list) {
            switch (b.getStatus()) {
                case "PAID" -> paid = paid.add(nz(b.getAmount()));
                case "APPROVED" -> approved = approved.add(nz(b.getAmount()));
                case "PENDING" -> pending = pending.add(nz(b.getAmount()));
                default -> { }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bonuses", list);
        out.put("totalPaid", paid);
        out.put("totalApproved", approved);
        out.put("totalPending", pending);
        out.put("totalAll", paid.add(approved).add(pending));
        return out;
    }

    private EmployeeBonus getBonus(Long id) {
        return bonusRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Bonus not found: " + id));
    }

    private String prettyType(String t) {
        if (t == null) return "";
        return t.charAt(0) + t.substring(1).toLowerCase().replace('_', ' ');
    }

    /** Best-effort push to the employee's linked User (by email); silent if none. */
    private void notifyEmployeeUser(Employee employee, String title, String body) {
        if (employee == null || employee.getEmail() == null) return;
        userRepository.findByEmail(employee.getEmail()).ifPresent(u ->
                notificationService.dispatch(title, body, "HR", u.getId(), "/employee/salary"));
    }

    // ============================================================ hourly pay register

    /**
     * Per-employee hourly-pay earnings for a month: for every hourly-paid employee, sum the persisted
     * attendance worked/overtime hours and day earnings. Answers "which employee gets how much".
     */
    public Map<String, Object> hourlyPayRegister(int month, int year) {
        YearMonth ym = YearMonth.of(year, month);
        LocalDate from = ym.atDay(1), to = ym.atEndOfMonth();
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal grand = BigDecimal.ZERO;
        for (Employee e : employeeRepository.findAll()) {
            if (Boolean.TRUE.equals(e.getIsDeleted())) continue;
            if (e.getHourlyRate() == null) continue; // only hourly-paid employees
            List<Attendance> days = attendanceRepository.findByEmployeeIdAndDateBetween(e.getId(), from, to);
            BigDecimal worked = BigDecimal.ZERO, ot = BigDecimal.ZERO, earned = BigDecimal.ZERO;
            for (Attendance a : days) {
                worked = worked.add(nz(a.getWorkedHours()));
                ot = ot.add(nz(a.getOvertimeHours()));
                earned = earned.add(nz(a.getDayEarnings()));
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("employeeId", e.getId());
            row.put("employeeName", (nzs(e.getFirstName()) + " " + nzs(e.getLastName())).trim());
            row.put("employeeCode", e.getEmployeeCode());
            row.put("hourlyRate", e.getHourlyRate());
            row.put("overtimeMultiplier", e.getOvertimeMultiplier());
            row.put("workedHours", worked);
            row.put("overtimeHours", ot);
            row.put("earnings", earned);
            row.put("daysPresent", days.size());
            rows.add(row);
            grand = grand.add(earned);
        }
        rows.sort((a, b) -> ((BigDecimal) b.get("earnings")).compareTo((BigDecimal) a.get("earnings")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("month", month);
        out.put("year", year);
        out.put("rows", rows);
        out.put("totalEarnings", grand);
        out.put("employeeCount", rows.size());
        return out;
    }

    /** HR sets an employee's hourly wage config. Employee-side is read-only. */
    @Transactional
    public Employee setHourlyRate(Long employeeId, BigDecimal hourlyRate, BigDecimal overtimeMultiplier) {
        Employee e = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found: " + employeeId));
        e.setHourlyRate(hourlyRate);
        if (overtimeMultiplier != null) e.setOvertimeMultiplier(overtimeMultiplier);
        return employeeRepository.save(e);
    }

    /**
     * HR saves the full hourly wage settings for an employee (rates, multipliers, cycle, payment method,
     * bank details). The form always sends the complete object, so fields are copied as-is. Employee-side
     * is read-only.
     */
    @Transactional
    public Employee saveWageSettings(Long employeeId, Employee payload) {
        Employee e = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found: " + employeeId));
        if (payload.getBaseSalary() != null && payload.getBaseSalary().signum() < 0)
            throw new IllegalArgumentException("Monthly salary can't be negative.");
        if (payload.getHourlyRate() != null && payload.getHourlyRate().signum() < 0)
            throw new IllegalArgumentException("Hourly rate can't be negative.");
        if (payload.getStandardDailyHours() != null
                && (payload.getStandardDailyHours().signum() <= 0 || payload.getStandardDailyHours().compareTo(BigDecimal.valueOf(24)) > 0))
            throw new IllegalArgumentException("Standard daily hours must be between 0 and 24.");
        if (payload.getWorkingDaysPerMonth() != null
                && (payload.getWorkingDaysPerMonth() < 1 || payload.getWorkingDaysPerMonth() > 31))
            throw new IllegalArgumentException("Working days per month must be between 1 and 31.");
        applyWageSettings(e, payload);
        return employeeRepository.save(e);
    }

    /**
     * Copy the wage fields the dialog edits onto an employee (managed for save, detached for preview).
     * Holiday/night rates and payroll cycle are no longer edited (they never affected pay) and are left as-is.
     */
    private static void applyWageSettings(Employee e, Employee payload) {
        e.setSalaryType(payload.getSalaryType() != null ? payload.getSalaryType() : "HOURLY");
        if (payload.getBaseSalary() != null) e.setBaseSalary(payload.getBaseSalary()); // monthly salary
        e.setHourlyRate(payload.getHourlyRate());
        e.setOvertimeRate(payload.getOvertimeRate());
        e.setWeekendRate(payload.getWeekendRate());
        if (payload.getOvertimeMultiplier() != null) e.setOvertimeMultiplier(payload.getOvertimeMultiplier());
        if (payload.getStandardDailyHours() != null) e.setStandardDailyHours(payload.getStandardDailyHours());
        if (payload.getWorkingDaysPerMonth() != null) e.setWorkingDaysPerMonth(payload.getWorkingDaysPerMonth());
        e.setMaxDailyHours(payload.getMaxDailyHours());
        if (payload.getBonusEligible() != null) e.setBonusEligible(payload.getBonusEligible());
        e.setPaymentMethod(payload.getPaymentMethod());
        if (payload.getBankAccount() != null) e.setBankAccount(payload.getBankAccount());
        if (payload.getIfsc() != null) e.setIfsc(payload.getIfsc());
    }

    // ============================================================ manual deductions
    private static final List<String> DEDUCTION_TYPES =
            List.of("FINE", "DAMAGE", "ADVANCE_RECOVERY", "LOAN_RECOVERY", "OTHER");

    /** HR records a manual deduction (fine / damage / other). Starts PENDING → {@link #approveDeduction}. */
    @Transactional
    public EmployeeDeduction createDeduction(Long employeeId, EmployeeDeduction payload) {
        Employee employee = employeeRepository.findById(employeeId)
                .orElseThrow(() -> new ResourceNotFoundException("Employee not found: " + employeeId));
        if (payload.getAmount() == null || payload.getAmount().signum() <= 0) {
            throw new IllegalArgumentException("Deduction amount must be greater than zero");
        }
        String type = payload.getDeductionType() == null ? "OTHER" : payload.getDeductionType().toUpperCase();
        if (!DEDUCTION_TYPES.contains(type)) {
            throw new IllegalArgumentException("Unknown deduction type: " + type);
        }
        EmployeeDeduction d = new EmployeeDeduction();
        d.setEmployee(employee);
        d.setDeductionType(type);
        d.setAmount(payload.getAmount());
        d.setReason(payload.getReason());
        d.setDeductionDate(payload.getDeductionDate() != null ? payload.getDeductionDate() : LocalDate.now());
        d.setTargetMonth(payload.getTargetMonth());
        d.setTargetYear(payload.getTargetYear());
        d.setStatus("PENDING");
        return deductionRepository.save(d);
    }

    @Transactional
    public EmployeeDeduction approveDeduction(Long id, User approver) {
        EmployeeDeduction d = deductionRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Deduction not found: " + id));
        if (!"PENDING".equals(d.getStatus())) {
            throw new IllegalStateException("Only a PENDING deduction can be approved");
        }
        d.setStatus("APPROVED");
        d.setApprovedBy(approver);
        d.setDecidedAt(LocalDateTime.now());
        return deductionRepository.save(d);
    }

    public List<EmployeeDeduction> deductionsForEmployee(Long employeeId) {
        return deductionRepository.findByEmployeeIdAndIsDeletedFalseOrderByIdDesc(employeeId);
    }

    public List<EmployeeDeduction> allDeductions(String status) {
        return (status == null || status.isBlank())
                ? deductionRepository.findByIsDeletedFalseOrderByIdDesc()
                : deductionRepository.findByStatusAndIsDeletedFalseOrderByIdDesc(status.toUpperCase());
    }

    private String nzs(String s) { return s == null ? "" : s; }

    private String inr(BigDecimal v) {
        return "₹" + (v == null ? "0" : v.stripTrailingZeros().toPlainString());
    }

    // ============================================================ finance dashboard
    public Map<String, Object> financeDashboard() {
        LocalDate now = LocalDate.now();
        int month = now.getMonthValue(), year = now.getYear();

        Map<String, Object> employee = new LinkedHashMap<>();
        employee.put("payrollDue", salaryRepository.sumNetByMonthYearAndStatus(month, year, "PENDING"));
        employee.put("salaryPaidThisMonth", salaryRepository.sumNetByMonthYearAndStatus(month, year, "PAID"));
        employee.put("salaryPaidYtd", salaryRepository.sumPaidNetByYear(year));
        employee.put("advancesOutstanding", nz(advanceRepository.sumOutstandingAdvances()));
        employee.put("loansOutstanding", nz(loanRepository.sumOutstandingLoans()));

        Map<String, Object> contractor = new LinkedHashMap<>();
        contractor.put("outstandingPayments", nz(billRepository.sumAllOutstanding()));
        BigDecimal upcoming = billRepository.findPayable().stream()
                .map(ContractorBill::getBalanceAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        contractor.put("upcomingPayments", upcoming);
        BigDecimal overdue = paymentRepository.findByStatusOrderByIdDesc("OVERDUE").stream()
                .map(ContractorPayment::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        contractor.put("overduePayments", overdue);
        contractor.put("contractValue", nz(workPackageRepository.sumAllApprovedCost()));
        contractor.put("paymentRequestsPendingApproval", billRepository.findPendingApproval().size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("employee", employee);
        out.put("contractor", contractor);
        return out;
    }

    // ============================================================ reports
    public Object report(String type, Integer month, Integer year) {
        String r = type == null ? "" : type.toLowerCase();
        switch (r) {
            case "payroll-register":
                return (month != null && year != null) ? getRegister(month, year)
                        : salaryRepository.findAll();
            case "advances":
                return advanceRepository.findAll();
            case "loans":
                return loanRepository.findAll();
            case "salary-history":
            case "attendance-vs-payroll":
            default:
                return salaryRepository.findAll();
        }
    }

    // ============================================================ helpers
    private static PayrollRecovery recovery(SalaryRecord rec, String type, Long sourceId, BigDecimal amount) {
        PayrollRecovery pr = new PayrollRecovery();
        pr.setSalaryRecord(rec);
        pr.setSourceType(type);
        pr.setSourceId(sourceId);
        pr.setAmount(amount);
        return pr;
    }

    private static BigDecimal pct(BigDecimal base, BigDecimal percentage) {
        if (base == null || percentage == null || percentage.signum() == 0) return BigDecimal.ZERO;
        return base.multiply(percentage).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
