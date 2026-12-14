package com.arudra.crm.service;

import com.arudra.crm.annotation.LogActivity;
import com.arudra.crm.entity.*;
import com.arudra.crm.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The employee's own view of the HR system, scoped to the {@link Employee} master record linked
 * to the signed-in {@link User} by shared email. Every read and write here re-derives that
 * employee from the security context — an employee can never address another employee's
 * attendance, leave, salary or documents by id (the URL-manipulation guard the spec requires).
 *
 * <p>Task/project data lives on the assignment layer (keyed by {@code users.id}); this service
 * delegates those to {@link EmployeeTaskService} with the current {@link User}. HR master data
 * (profile, attendance, leave, salary, documents) is keyed by {@code employees.id}.
 */
@Service
public class EmployeePortalService {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(EmployeePortalService.class);


    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private AttendanceRepository attendanceRepository;
    @Autowired private LeaveRequestRepository leaveRequestRepository;
    @Autowired private SalaryRecordRepository salaryRecordRepository;
    @Autowired private com.arudra.crm.repository.PayslipLineItemRepository payslipLineItemRepository;
    @Autowired private PayslipSettingsService payslipSettings;
    @Autowired private EmployeeCelebrationService celebrationService;
    @Autowired private EmployeeDocumentRepository documentRepository;
    @Autowired private NotificationRepository notificationRepository;
    @Autowired private EmployeeTaskService employeeTaskService;
    @Autowired private TaskCancelRequestService taskCancelRequestService;
    @Autowired private EmployeeTimeService employeeTimeService;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    // Phase 2 — operational self-service (reuse the existing company services, self-scoped here).
    @Autowired private MaterialRequestService materialRequestService;
    @Autowired private MaterialRequestRepository materialRequestRepository;
    @Autowired private LeadService leadService;
    @Autowired private LeadRepository leadRepository;
    @Autowired private ProductRepository productRepository;
    // Phase 3 — net-new self-service modules
    @Autowired private ManpowerRequestRepository manpowerRequestRepository;
    @Autowired private DailyReportRepository dailyReportRepository;
    @Autowired private PersonalReminderRepository personalReminderRepository;
    @Autowired private ProjectRepository projectRepository;
    @Autowired private TaskRepository taskRepository;
    @Autowired private ProjectActivityLogRepository projectActivityLogRepository;
    @Autowired private NotificationService notificationService;
    @Autowired private EmployeeBonusRepository bonusRepository;
    @Autowired private EmployeeLoanRepository loanRepository;
    @Autowired private EmployeeAdvanceRepository advanceRepository;
    @Autowired private PayrollRequestRepository payrollRequestRepository;
    @Autowired private PayrollService payrollService;
    @Autowired private FinanceService financeService;

    /** Annual leave allowance used to derive a simple balance until a policy engine exists. */
    private static final int DEFAULT_ANNUAL_LEAVE = 24;

    /** Resolves the employee behind the signed-in user, or fails loudly. */
    public Employee requireEmployee(User currentUser) {
        if (currentUser == null) {
            throw new IllegalStateException("Not authenticated.");
        }
        return employeeRepository.findByUserIdAndIsDeletedFalse(currentUser.getId())
                .orElseThrow(() -> new IllegalStateException(
                        "This login is not linked to an employee record."));
    }

    // =====================================================================
    // Profile
    // =====================================================================

    public Employee getProfile(User currentUser) {
        return requireEmployee(currentUser);
    }

    // =====================================================================
    // Dashboard
    // =====================================================================

    public Map<String, Object> getDashboard(User currentUser) {
        Employee employee = requireEmployee(currentUser);
        Long empId = employee.getId();
        LocalDate today = LocalDate.now();

        Map<String, Object> dash = new LinkedHashMap<>();
        dash.put("employee", employee);

        // Today's attendance (own record for today, if any)
        Attendance todayAtt = attendanceRepository.findByEmployeeIdAndDateBetween(empId, today, today)
                .stream().findFirst().orElse(null);
        dash.put("todayAttendance", todayAtt == null ? "NOT_MARKED" : todayAtt.getStatus());
        dash.put("todayCheckIn", todayAtt == null ? null : todayAtt.getCheckInTime());
        dash.put("todayCheckOut", todayAtt == null ? null : todayAtt.getCheckOutTime());

        // Tasks (assignment layer — keyed by the user)
        Map<String, Object> taskHome = employeeTaskService.getHome(currentUser);
        dash.put("todaysTasks", taskHome.get("dueToday"));
        dash.put("overdueTasks", taskHome.get("overdue"));
        dash.put("upcomingDeadlines", taskHome.get("upcoming"));

        // Projects
        dash.put("assignedProjects", employeeTaskService.getMyProjects(currentUser).size());

        // Leave
        List<LeaveRequest> pendingLeaves = leaveRequestRepository.findByEmployeeIdAndStatus(empId, "PENDING");
        dash.put("pendingLeaves", pendingLeaves.size());
        dash.put("leaveBalance", leaveBalanceRemaining(empId, today.getYear()));

        // Salary status (latest released payslip)
        List<SalaryRecord> records = releasedPayslips(empId);
        SalaryRecord latest = records.isEmpty() ? null : records.get(0);
        dash.put("lastSalaryStatus", latest == null ? "NONE" : latest.getStatus());
        dash.put("lastSalaryMonth", latest == null ? null : latest.getMonth() + "/" + latest.getYear());

        // Notifications (recipient = user id)
        dash.put("unreadNotifications", notificationRepository.countByRecipientIdAndIsReadFalse(currentUser.getId()));

        // Live time-clock + hourly earnings (today / week / month + running)
        Map<String, Object> time = employeeTimeService.getStatus(currentUser);
        dash.put("time", time);

        // Profile completion
        dash.put("profileCompletion", profileCompletion(employee));

        // --- My Performance (personal stats only) ---------------------------
        Map<String, Object> weekly = employeeTimeService.getTimesheet(currentUser, "WEEKLY");
        int attendancePct = attendancePercentage(empId, today);
        long completedWeek = ((Number) taskHome.getOrDefault("completedThisWeek", 0)).longValue();
        long tasksPending = ((Number) taskHome.getOrDefault("pending", 0)).longValue();
        long completedToday = ((Number) taskHome.getOrDefault("completedToday", 0)).longValue();
        long taskDenom = completedWeek + tasksPending;
        int taskCompletionRate = taskDenom == 0 ? 0 : (int) Math.round(completedWeek * 100.0 / taskDenom);

        Map<String, Object> performance = new LinkedHashMap<>();
        performance.put("tasksCompletedThisWeek", completedWeek);
        performance.put("tasksCompletedToday", completedToday);
        performance.put("tasksPending", tasksPending);
        performance.put("hoursToday", time.get("todayHours"));
        performance.put("hoursThisWeek", weekly.get("totalHours"));
        performance.put("overtimeHours", weekly.get("totalOvertime"));
        performance.put("monthEarnings", time.get("monthEarnings"));
        performance.put("attendancePercentage", attendancePct);
        // Transparent heuristic: mean of attendance % and this-week task completion rate.
        performance.put("productivityScore", (int) Math.round((attendancePct + taskCompletionRate) / 2.0));
        dash.put("performance", performance);

        // --- My Requests (own counts) ---------------------------------------
        List<MaterialRequest> myMaterial = materialRequestRepository.findByRequestedByIdOrderByIdDesc(currentUser.getId());
        List<ManpowerRequest> myManpower = manpowerRequestRepository.findByRequestedByIdAndIsDeletedFalseOrderByIdDesc(currentUser.getId());
        List<Map<String, Object>> myLeads = getMyLeads(currentUser);
        List<DailyReport> myReports = dailyReportRepository.findByEmployeeIdAndIsDeletedFalseOrderByReportDateDescIdDesc(currentUser.getId());

        Map<String, Object> requests = new LinkedHashMap<>();
        requests.put("materialRequests", myMaterial.size());
        requests.put("manpowerRequests", myManpower.size());
        requests.put("leaveRequests", pendingLeaves.size());
        requests.put("leads", myLeads.size());
        requests.put("dailyReports", myReports.size());
        long pendingApprovals = myMaterial.stream().filter(m -> "PENDING".equals(m.getStatus())).count()
                + myManpower.stream().filter(m -> "PENDING".equals(m.getStatus())).count()
                + pendingLeaves.size();
        requests.put("pendingApprovals", pendingApprovals);
        dash.put("requests", requests);

        // --- Recent Activity ------------------------------------------------
        Map<String, Object> recent = new LinkedHashMap<>();
        recent.put("latestMaterialRequest", myMaterial.isEmpty() ? null
                : Map.of("label", myMaterial.get(0).getRequestNumber(), "status", myMaterial.get(0).getStatus()));
        recent.put("latestManpowerRequest", myManpower.isEmpty() ? null
                : Map.of("label", myManpower.get(0).getRequestNumber(), "status", myManpower.get(0).getStatus()));
        recent.put("latestLead", myLeads.isEmpty() ? null
                : Map.of("label", String.valueOf(myLeads.get(0).get("name")),
                         "status", String.valueOf(myLeads.get(0).getOrDefault("status", ""))));
        recent.put("latestDailyReport", myReports.isEmpty() ? null
                : Map.of("label", String.valueOf(myReports.get(0).getReportDate()), "status", myReports.get(0).getStatus()));
        recent.put("lastAttendance", todayAtt == null ? null
                : Map.of("label", String.valueOf(today), "status", todayAtt.getStatus()));
        dash.put("recentActivity", recent);

        return dash;
    }

    /**
     * Attendance % for the current month so far: present-equivalent days over elapsed working days
     * (every day except Sunday counts as a working day — the business runs a 6-day week). Returns
     * 0 when no working days have elapsed.
     */
    private int attendancePercentage(Long employeeId, LocalDate today) {
        LocalDate monthStart = today.withDayOfMonth(1);
        int workingDays = 0;
        for (LocalDate d = monthStart; !d.isAfter(today); d = d.plusDays(1)) {
            if (d.getDayOfWeek() != java.time.DayOfWeek.SUNDAY) workingDays++;
        }
        if (workingDays == 0) return 0;
        double present = attendanceRepository.findByEmployeeIdAndDateBetween(employeeId, monthStart, today).stream()
                .mapToDouble(a -> "PRESENT".equals(a.getStatus()) ? 1.0 : "HALF_DAY".equals(a.getStatus()) ? 0.5 : 0.0)
                .sum();
        return (int) Math.round(Math.min(100.0, present * 100.0 / workingDays));
    }

    // =====================================================================
    // Profile self-edit + password
    // =====================================================================

    /*
     * NOTE: Employee self-edits of profile fields (phone / emergency contact / photo) no longer write
     * directly here — they go through {@link ProfileChangeRequestService} and require admin approval
     * before touching the master record. Password change (below) stays an instant self-service action.
     */

    @LogActivity(module = "EMPLOYEE_PORTAL", action = "PASSWORD_CHANGE")
    @Transactional
    public void changePassword(User currentUser, String currentPassword, String newPassword) {
        requireEmployee(currentUser); // must be a linked employee
        User user = userRepository.findByEmail(currentUser.getEmail())
                .orElseThrow(() -> new IllegalStateException("Login account not found."));
        if (currentPassword == null || !passwordEncoder.matches(currentPassword, user.getPassword())) {
            throw new IllegalArgumentException("Current password is incorrect.");
        }
        String problem = com.arudra.crm.security.PasswordPolicy.validate(newPassword, user.getEmail());
        if (problem != null) {
            throw new IllegalArgumentException(problem);
        }
        user.setPassword(passwordEncoder.encode(newPassword));
        user.setMustChangePassword(false);
        userRepository.save(user);
        refreshTokenService.revokeAll(user); // sign out other devices
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    // =====================================================================
    // Attendance
    // =====================================================================

    public List<Attendance> getAttendance(User currentUser, LocalDate from, LocalDate to) {
        Employee employee = requireEmployee(currentUser);
        if (from == null) from = LocalDate.now().withDayOfMonth(1);
        if (to == null) to = from.plusMonths(1).minusDays(1);
        return attendanceRepository.findByEmployeeIdAndDateBetween(employee.getId(), from, to);
    }

    // =====================================================================
    // Leave
    // =====================================================================

    public List<LeaveRequest> getLeaves(User currentUser) {
        return leaveRequestRepository.findByEmployeeId(requireEmployee(currentUser).getId());
    }

    public Map<String, Object> getLeaveBalance(User currentUser) {
        Employee employee = requireEmployee(currentUser);
        int year = LocalDate.now().getYear();
        int taken = leaveDaysTaken(employee.getId(), year);
        Map<String, Object> balance = new LinkedHashMap<>();
        balance.put("annualAllowance", DEFAULT_ANNUAL_LEAVE);
        balance.put("taken", taken);
        balance.put("remaining", Math.max(0, DEFAULT_ANNUAL_LEAVE - taken));
        return balance;
    }

    /** Applies for leave against the signed-in employee. Employee id is server-set, never trusted from the body. */
    @Transactional
    public LeaveRequest applyLeave(User currentUser, LeaveRequest request) {
        Employee employee = requireEmployee(currentUser);
        if (request.getStartDate() == null || request.getEndDate() == null) {
            throw new IllegalArgumentException("Start and end date are required.");
        }
        if (request.getEndDate().isBefore(request.getStartDate())) {
            throw new IllegalArgumentException("End date cannot be before start date.");
        }
        request.setId(null);
        request.setEmployee(employee);
        request.setStatus("PENDING");
        request.setApprovedBy(null);
        // HR/admins action pending leave from their existing leave queue (/api/hr/leaves).
        return leaveRequestRepository.save(request);
    }

    // =====================================================================
    // Salary
    // =====================================================================

    /** Payslip statuses an employee may see. A PENDING one is visible as soon as HR generates it, but
     *  still open to HR edits until approved, so the portal labels it "not final". */
    private static final java.util.Set<String> RELEASED_PAYSLIP_STATUSES = java.util.Set.of("PENDING", "APPROVED", "PAID");

    /** HR's "release payslip to employee at" preset narrows which of those statuses are shown. */
    private boolean released(SalaryRecord r) {
        if (r.getStatus() == null) return false;
        String st = r.getStatus().toUpperCase();
        if (!RELEASED_PAYSLIP_STATUSES.contains(st)) return false;
        return switch (payslipSettings.get().getVisibility().getReleaseOn()) {
            case "PAID" -> st.equals("PAID");
            case "APPROVED" -> st.equals("APPROVED") || st.equals("PAID");
            default -> true;
        };
    }

    /** The employee's approved/paid payslips, latest first. */
    private List<SalaryRecord> releasedPayslips(Long employeeId) {
        return salaryRecordRepository.findByEmployeeIdOrderByYearDescMonthDesc(employeeId)
                .stream().filter(this::released).toList();
    }

    /** The signed-in employee's gift cards (money given: bonus, incentive, allowance, salary). */
    public Map<String, Object> getCelebrations(User currentUser) {
        return celebrationService.mine(requireEmployee(currentUser).getId());
    }

    public void openCelebration(User currentUser, Long id) {
        celebrationService.open(requireEmployee(currentUser).getId(), id);
    }

    public void openAllCelebrations(User currentUser) {
        celebrationService.openAll(requireEmployee(currentUser).getId());
    }

    public List<SalaryRecord> getPayslips(User currentUser) {
        return releasedPayslips(requireEmployee(currentUser).getId());
    }

    public SalaryRecord getPayslip(User currentUser, Long recordId) {
        Employee employee = requireEmployee(currentUser);
        SalaryRecord record = salaryRecordRepository.findById(recordId)
                .orElseThrow(() -> new IllegalStateException("Payslip not found."));
        if (record.getEmployee() == null || !record.getEmployee().getId().equals(employee.getId())) {
            throw new IllegalStateException("This payslip does not belong to you.");
        }
        if (!released(record)) {
            throw new IllegalStateException("This payslip isn't available.");
        }
        record.setLineItems(payslipLineItemRepository.findBySalaryRecordIdAndIsDeletedFalseOrderByIdAsc(record.getId()));
        return record;
    }

    /** Dry-run payslip for the signed-in employee's own month (nothing is saved). */
    public SalaryRecord previewMyPayslip(User currentUser, int month, int year) {
        Employee employee = requireEmployee(currentUser);
        java.time.YearMonth ym = java.time.YearMonth.of(year, month);
        if (ym.isAfter(java.time.YearMonth.now())) {
            throw new IllegalStateException("A future month can't be previewed.");
        }
        return payrollService.previewPayslip(employee.getId(), month, year);
    }

    public Map<String, Object> getSalarySummary(User currentUser) {
        Employee employee = requireEmployee(currentUser);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("baseSalary", employee.getBaseSalary());
        summary.put("salaryType", employee.getSalaryType());
        summary.put("hourlyRate", employee.getHourlyRate());
        summary.put("payslips", releasedPayslips(employee.getId()));
        summary.putAll(getMyBonuses(currentUser));
        return summary;
    }

    /**
     * The employee's own bonus ledger (project-completion / performance / other), as compact maps so the
     * account view never leaks other employees' data or trips Jackson on lazy relations. Totals included.
     */
    /** Home-page "My rewards": leads / projects / Google reviews, paid vs pending. */
    public Map<String, Object> getMyRewards(User currentUser, Integer month, Integer year) {
        java.time.YearMonth ym = (month != null && year != null) ? java.time.YearMonth.of(year, month) : null;
        return payrollService.rewardSummary(requireEmployee(currentUser), ym);
    }

    /** Lead or project incentives with the tasks completed on each (portal month-by-month list). */
    public Map<String, Object> getMyRewardHistory(User currentUser, String type) {
        return payrollService.rewardHistory(requireEmployee(currentUser), "projects".equalsIgnoreCase(type));
    }

    public Map<String, Object> getMyBonuses(User currentUser) {
        Employee employee = requireEmployee(currentUser);
        List<EmployeeBonus> list = bonusRepository.findByEmployeeIdAndIsDeletedFalseOrderByIdDesc(employee.getId());
        java.math.BigDecimal paid = java.math.BigDecimal.ZERO, pending = java.math.BigDecimal.ZERO;
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (EmployeeBonus b : list) {
            java.math.BigDecimal amt = b.getAmount() == null ? java.math.BigDecimal.ZERO : b.getAmount();
            if ("PAID".equals(b.getStatus())) paid = paid.add(amt);
            else pending = pending.add(amt); // PENDING + APPROVED are both "coming to you"
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", b.getId());
            row.put("bonusType", b.getBonusType());
            row.put("amount", amt);
            row.put("status", b.getStatus());
            row.put("reason", b.getReason());
            row.put("awardDate", b.getAwardDate());
            row.put("projectName", b.getProject() != null ? b.getProject().getProjectName() : null);
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bonuses", rows);
        out.put("bonusPaidTotal", paid);
        out.put("bonusPendingTotal", pending);
        return out;
    }

    /**
     * A month-by-month earnings preview for the signed-in employee, from their date of joining to the
     * current month (most recent first). This is a <b>read-only computation</b> — it never creates a
     * {@link SalaryRecord}, so the admin/finance payroll-run + approval workflow stays the single
     * source of official payslips. For each month it reports:
     * <ul>
     *   <li><b>amount</b> — the pay earned for work: for HOURLY staff this is regular+overtime
     *       earnings summed from attendance (via the same {@link EmployeeTimeService} engine payroll
     *       uses); for salaried staff it is the active salary structure's gross (or base salary).</li>
     *   <li><b>incentive</b> — INCENTIVE-type bonuses awarded that month; <b>bonus</b> — other
     *       bonuses that month.</li>
     *   <li><b>official</b> — the id/status/net of an already-generated payslip for that month, if
     *       one exists (so the UI can link to the official document); otherwise the row is a preview.</li>
     * </ul>
     */
    public List<Map<String, Object>> getMonthlyEarnings(User currentUser) {
        Employee emp = requireEmployee(currentUser);
        java.time.YearMonth cur = java.time.YearMonth.now();
        java.time.YearMonth from = emp.getDateOfJoining() != null
                ? java.time.YearMonth.from(emp.getDateOfJoining()) : cur;
        // Guard against an unset/absurd joining date so the list never explodes.
        if (from.isAfter(cur)) from = cur;
        if (from.isBefore(cur.minusMonths(120))) from = cur.minusMonths(120);

        boolean hourly = "HOURLY".equalsIgnoreCase(emp.getSalaryType())
                || (!"MONTHLY".equalsIgnoreCase(emp.getSalaryType())
                    && emp.getHourlyRate() != null && emp.getHourlyRate().signum() > 0);

        java.math.BigDecimal monthlyGross = nz(emp.getBaseSalary());

        // Approved/paid payslips, indexed by year*100+month (keep the latest per month).
        Map<Integer, SalaryRecord> official = new java.util.HashMap<>();
        for (SalaryRecord r : releasedPayslips(emp.getId())) {
            if (r.getYear() != null && r.getMonth() != null) {
                official.putIfAbsent(r.getYear() * 100 + r.getMonth(), r);
            }
        }

        // Bonuses bucketed by award month → [incentive, otherBonus].
        Map<Integer, java.math.BigDecimal[]> bonusByMonth = new java.util.HashMap<>();
        for (EmployeeBonus b : bonusRepository.findByEmployeeIdAndIsDeletedFalseOrderByIdDesc(emp.getId())) {
            if (b.getAwardDate() == null) continue;
            int key = b.getAwardDate().getYear() * 100 + b.getAwardDate().getMonthValue();
            java.math.BigDecimal[] agg = bonusByMonth.computeIfAbsent(key,
                    k -> new java.math.BigDecimal[]{java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO});
            java.math.BigDecimal amt = nz(b.getAmount());
            if ("INCENTIVE".equalsIgnoreCase(b.getBonusType())) agg[0] = agg[0].add(amt);
            else agg[1] = agg[1].add(amt);
        }

        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (java.time.YearMonth ym = cur; !ym.isBefore(from); ym = ym.minusMonths(1)) {
            int key = ym.getYear() * 100 + ym.getMonthValue();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month", ym.getMonthValue());
            row.put("year", ym.getYear());
            row.put("payType", hourly ? "HOURLY" : "MONTHLY");

            java.math.BigDecimal amount;
            if (hourly) {
                Map<String, Object> hs = employeeTimeService.hourlySummary(emp, ym.atDay(1), ym.atEndOfMonth());
                amount = nz((java.math.BigDecimal) hs.get("regularEarnings"))
                        .add(nz((java.math.BigDecimal) hs.get("overtimeEarnings")));
                row.put("workedHours", hs.get("workedHours"));
                row.put("overtimeHours", hs.get("overtimeHours"));
                row.put("attendanceDays", hs.get("attendanceDays"));
            } else {
                amount = monthlyGross;
            }

            java.math.BigDecimal[] bonusAgg = bonusByMonth.getOrDefault(key,
                    new java.math.BigDecimal[]{java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO});
            java.math.BigDecimal incentive = bonusAgg[0], bonus = bonusAgg[1];

            row.put("amount", scale(amount));
            row.put("incentive", scale(incentive));
            row.put("bonus", scale(bonus));
            row.put("total", scale(amount.add(incentive).add(bonus)));

            SalaryRecord off = official.get(key);
            if (off != null) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("id", off.getId());
                o.put("status", off.getStatus());
                o.put("netSalary", nz(off.getNetSalary()));
                row.put("official", o);
                row.put("preview", false);
            } else {
                row.put("official", null);
                row.put("preview", true);
                // Recent months: replace the rough estimate with the real payslip engine's dry run
                // (deductions, recoveries, lead/project/review lines) so the row matches the payslip.
                if (!ym.isBefore(cur.minusMonths(2))) {
                    try {
                        SalaryRecord pv = payrollService.previewPayslip(emp.getId(), ym.getMonthValue(), ym.getYear());
                        if (pv.getNetSalary() != null) {
                            row.put("total", scale(pv.getNetSalary()));
                            row.put("exact", true);
                        }
                    } catch (Exception ignored) { /* pay not set up / nothing to compute: keep the estimate */ }
                }
            }
            row.put("current", ym.equals(cur)); // the running (partial) month
            out.add(row);
        }
        return out;
    }

    private static java.math.BigDecimal nz(java.math.BigDecimal v) {
        return v == null ? java.math.BigDecimal.ZERO : v;
    }

    private static java.math.BigDecimal scale(java.math.BigDecimal v) {
        return v.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    // =====================================================================
    // Payroll requests (employee raises → admin approves)
    // =====================================================================

    /** The signed-in employee's own money requests (advance / loan repayment / other), latest first. */
    public List<PayrollRequest> getMyPayrollRequests(User currentUser) {
        Employee emp = requireEmployee(currentUser);
        return payrollRequestRepository.findByEmployeeIdAndIsDeletedFalseOrderByIdDesc(emp.getId());
    }

    /**
     * The employee's loans as compact maps (all of them, latest first, for the portal to display).
     * The repayment picker filters these to the still-outstanding ones on the client.
     */
    public List<Map<String, Object>> getMyLoans(User currentUser) {
        Employee emp = requireEmployee(currentUser);
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (EmployeeLoan l : loanRepository.findByEmployeeIdOrderByIdDesc(emp.getId())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", l.getId());
            m.put("principal", l.getPrincipal());
            m.put("emiAmount", l.getEmiAmount());
            m.put("recoveredAmount", l.getRecoveredAmount());
            m.put("balance", l.getBalance());
            m.put("status", l.getStatus());
            m.put("disbursedDate", l.getDisbursedDate());
            out.add(m);
        }
        return out;
    }

    /** The employee's salary advances as compact maps (all of them, latest first). */
    public List<Map<String, Object>> getMyAdvances(User currentUser) {
        Employee emp = requireEmployee(currentUser);
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (EmployeeAdvance a : advanceRepository.findByEmployeeIdOrderByIdDesc(emp.getId())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.getId());
            m.put("amount", a.getAmount());
            m.put("monthlyRecovery", a.getMonthlyRecovery());
            m.put("recoveredAmount", a.getRecoveredAmount());
            m.put("balance", a.getBalance());
            m.put("status", a.getStatus());
            m.put("reason", a.getReason());
            m.put("advanceDate", a.getAdvanceDate());
            out.add(m);
        }
        return out;
    }

    /**
     * Raise a payroll money request for the signed-in employee. employee + requestedBy are server-set from
     * the security context (never trusted from the body). A LOAN_REPAYMENT is validated to reference one of
     * this employee's own active loans. Persisted as PENDING; admin approves from the HR queue.
     */
    @LogActivity(module = "EMPLOYEE_PORTAL", action = "PAYROLL_REQUEST_CREATE")
    @Transactional
    public PayrollRequest createPayrollRequest(User currentUser, Map<String, Object> body) {
        Employee emp = requireEmployee(currentUser);
        String type = trimToNull((String) body.get("requestType"));
        if (type == null) throw new IllegalArgumentException("Request type is required.");
        type = type.toUpperCase();
        java.util.Set<String> allowed = java.util.Set.of(
                "ADVANCE", "REPAY", "LOAN_REPAYMENT", "ADVANCE_REPAYMENT", "SET_RECOVERY", "OTHER", "ALLOWANCE");
        if (!allowed.contains(type)) {
            throw new IllegalArgumentException("Unsupported request type.");
        }
        java.math.BigDecimal amount = asDecimal(body.get("amount"));
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("Amount must be greater than zero.");
        }

        PayrollRequest r = new PayrollRequest();
        r.setEmployee(emp);
        r.setRequestedBy(currentUser);
        r.setRequestType(type);
        r.setAmount(amount);
        r.setReason(trimToNull((String) body.get("reason")));
        r.setDirection("CREDIT".equalsIgnoreCase((String) body.get("direction")) && type.equals("OTHER")
                ? "CREDIT" : "DEBIT");

        LocalDate now = LocalDate.now();
        // Resolve + ownership-check any referenced loan / advance up front.
        Long loanId = asLong(body.get("loanId"));
        if (loanId != null) {
            EmployeeLoan loan = loanRepository.findById(loanId)
                    .orElseThrow(() -> new IllegalArgumentException("Loan not found."));
            if (loan.getEmployee() == null || !loan.getEmployee().getId().equals(emp.getId())) {
                throw new IllegalStateException("That loan does not belong to you.");
            }
            r.setLoanId(loanId);
        }
        Long advanceId = asLong(body.get("advanceId"));
        if (advanceId != null) {
            EmployeeAdvance adv = advanceRepository.findById(advanceId)
                    .orElseThrow(() -> new IllegalArgumentException("Advance not found."));
            if (adv.getEmployee() == null || !adv.getEmployee().getId().equals(emp.getId())) {
                throw new IllegalStateException("That advance does not belong to you.");
            }
            r.setAdvanceId(advanceId);
        }

        switch (type) {
            case "ADVANCE": // "Borrow money"
                r.setMonthlyRecovery(asDecimal(body.get("monthlyRecovery")));
                break;
            case "REPAY": { // "Repay money" — taken from that month's salary toward what they owe
                java.math.BigDecimal owed = payrollService.owedBalance(emp.getId());
                if (owed.signum() <= 0) throw new IllegalArgumentException("You don't owe anything right now.");
                if (amount.compareTo(owed) > 0) {
                    throw new IllegalArgumentException("You owe ₹" + owed.stripTrailingZeros().toPlainString()
                            + " — enter that or less.");
                }
                setTargetMonth(r, body, now);
                break;
            }
            case "SET_RECOVERY":
                // amount = the proposed monthly recovery / EMI; applied to the loan or advance on approval.
                if (loanId == null && advanceId == null) {
                    throw new IllegalArgumentException("Select the loan or advance to set the recovery plan for.");
                }
                break;
            case "ALLOWANCE": { // travel / food the employee spent; HR approves and may mark it already paid
                String at = trimToNull((String) body.get("allowanceType"));
                at = at == null ? "" : at.toUpperCase();
                if (!at.equals("TRAVEL") && !at.equals("FOOD")) throw new IllegalArgumentException("Choose travel or food.");
                LocalDate day = now;
                String ds = trimToNull(body.get("requestDate") == null ? null : body.get("requestDate").toString());
                if (ds != null) {
                    try { day = LocalDate.parse(ds); }
                    catch (java.time.format.DateTimeParseException e) { throw new IllegalArgumentException("Enter the date as yyyy-mm-dd."); }
                }
                if (day.isAfter(now)) throw new IllegalArgumentException("The date can't be in the future.");
                r.setAllowanceType(at);
                r.setRequestDate(day);
                r.setDirection("CREDIT");
                r.setTargetMonth(day.getMonthValue());
                r.setTargetYear(day.getYear());
                break;
            }
            case "LOAN_REPAYMENT":
                if (loanId == null) throw new IllegalArgumentException("Select the loan to repay.");
                setTargetMonth(r, body, now);
                break;
            case "ADVANCE_REPAYMENT":
                if (advanceId == null) throw new IllegalArgumentException("Select the advance to repay.");
                setTargetMonth(r, body, now);
                break;
            default: // OTHER
                setTargetMonth(r, body, now);
        }
        return payrollService.createPayrollRequest(r);
    }

    /** Sets the request's target month/year from the body, defaulting to the current month. */
    private void setTargetMonth(PayrollRequest r, Map<String, Object> body, LocalDate now) {
        Integer tm = asInt(body.get("targetMonth"));
        Integer ty = asInt(body.get("targetYear"));
        r.setTargetMonth(tm != null ? tm : now.getMonthValue());
        r.setTargetYear(ty != null ? ty : now.getYear());
    }

    // =====================================================================
    // Documents
    // =====================================================================

    public List<EmployeeDocument> getDocuments(User currentUser) {
        return documentRepository.findByEmployeeId(requireEmployee(currentUser).getId());
    }

    // =====================================================================
    // Projects (assignment layer)
    // =====================================================================

    public List<Map<String, Object>> getProjects(User currentUser) {
        requireEmployee(currentUser); // guard: only employees reach this view
        return employeeTaskService.getMyProjects(currentUser);
    }

    /** Other active projects (not the employee's own) that have tasks they can pick up. */
    public List<Map<String, Object>> getOtherProjects(User currentUser) {
        requireEmployee(currentUser);
        return employeeTaskService.getOtherProjects(currentUser);
    }

    /** The unassigned, pickable tasks in a project. */
    public List<Map<String, Object>> getProjectOpenTasks(User currentUser, Long projectId) {
        requireEmployee(currentUser);
        return employeeTaskService.getProjectOpenTasks(projectId, currentUser);
    }

    /** Pick up (self-assign) an unassigned task in any project. */
    @Transactional
    public void pickUpTask(User currentUser, Long taskId) {
        requireEmployee(currentUser);
        employeeTaskService.selfAssign(taskId, currentUser);
    }

    /** Join an already-owned collaborative task as a participant. */
    @Transactional
    public void joinTask(User currentUser, Long taskId) {
        requireEmployee(currentUser);
        employeeTaskService.joinTask(taskId, currentUser);
    }

    @Transactional
    public Map<String, Object> requestCancel(User currentUser, Long taskId, String reasonCode, String reason) {
        requireEmployee(currentUser);
        return taskCancelRequestService.request(taskId, currentUser, reasonCode, reason);
    }

    @Transactional
    public Map<String, Object> projectQuotationLink(User currentUser, Long taskId) {
        requireEmployee(currentUser);
        return employeeTaskService.projectQuotationLink(taskId, currentUser);
    }

    public List<Map<String, Object>> helperCandidates(User currentUser, Long taskId) {
        requireEmployee(currentUser);
        return employeeTaskService.helperCandidates(taskId, currentUser);
    }

    @Transactional
    public void addHelper(User currentUser, Long taskId, Long helperId) {
        requireEmployee(currentUser);
        employeeTaskService.addHelper(taskId, helperId, currentUser);
    }

    /** The shared Task Pool: eligible AVAILABLE tasks this employee can pick up. */
    public List<Map<String, Object>> getAvailablePool(User currentUser) {
        requireEmployee(currentUser);
        return employeeTaskService.getAvailablePool(currentUser);
    }

    // =====================================================================
    // Material Requests (operational — reuses MaterialRequestService, self-scoped)
    // =====================================================================

    /** Only the material requests this user raised. */
    public List<MaterialRequest> getMyMaterialRequests(User currentUser) {
        requireEmployee(currentUser);
        return materialRequestService.getMine(currentUser.getId());
    }

    /** One of the user's own material requests, guarded against reading someone else's by id. */
    public MaterialRequest getMyMaterialRequest(User currentUser, Long id) {
        requireEmployee(currentUser);
        MaterialRequest mr = materialRequestRepository.findById(id)
                .orElseThrow(() -> new IllegalStateException("Material request not found."));
        if (mr.getRequestedBy() == null || !mr.getRequestedBy().getId().equals(currentUser.getId())) {
            throw new IllegalStateException("This material request does not belong to you.");
        }
        return mr;
    }

    /**
     * Raises a material request for the signed-in employee. requestedBy is server-set from the
     * security context (never trusted from the body). Priority and expected date aren't columns on
     * the request entity, so they're folded into the remarks note for the approver to see.
     */
    @LogActivity(module = "EMPLOYEE_PORTAL", action = "MATERIAL_REQUEST_CREATE")
    @Transactional
    @SuppressWarnings("unchecked")
    public MaterialRequest createMaterialRequest(User currentUser, Map<String, Object> body) {
        requireEmployee(currentUser);
        Long taskId = asLong(body.get("taskId"));
        Long projectId = asLong(body.get("projectId"));
        Long warehouseId = asLong(body.get("warehouseId"));
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.get("items");
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("At least one material line is required.");
        }
        StringBuilder remarks = new StringBuilder();
        if (notBlank((String) body.get("reason"))) remarks.append(body.get("reason"));
        if (notBlank((String) body.get("priority"))) remarks.append(" | Priority: ").append(body.get("priority"));
        if (notBlank((String) body.get("expectedDate"))) remarks.append(" | Expected: ").append(body.get("expectedDate"));
        return materialRequestService.create(taskId, projectId, warehouseId, items,
                remarks.length() == 0 ? null : remarks.toString().trim(), currentUser);
    }

    /** Product-name lookup for the mobile material picker — names/units only, never stock levels. */
    public List<Map<String, Object>> searchMaterials(User currentUser, String q) {
        requireEmployee(currentUser);
        var page = productRepository.searchProducts(q == null ? "" : q.trim(),
                org.springframework.data.domain.PageRequest.of(0, 20));
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (Product p : page.getContent()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("name", p.getName());
            m.put("unit", p.getUnit());
            out.add(m);
        }
        return out;
    }

    // =====================================================================
    // Leads (create-only + own-leads — reuses LeadService)
    // =====================================================================

    /** Leads this employee raised (owns), most recent first. */
    public List<Map<String, Object>> getMyLeads(User currentUser) {
        requireEmployee(currentUser);
        return leadRepository.findByLeadOwnerIdAndIsDeletedFalseOrderByIdDesc(currentUser.getId())
                .stream().map(this::leadSummary).toList();
    }

    /** Every lead in the app, paged, with the portal's filters. Any employee may view. */
    public Map<String, Object> getAllLeads(User currentUser, String search, String status, String enquiryType,
            String category, List<String> categoryIn, List<String> categoryNotIn, String product, String service,
            LocalDate from, Boolean noGpsPin, int page) {
        requireEmployee(currentUser);
        Boolean converted = "Converted".equals(status) ? Boolean.TRUE : null;
        String exact = converted != null || status == null || status.isBlank() ? null : status;
        var result = leadService.getLeads(search, exact, null, null, null, null, null, null, null, converted,
                null, null, from, null, null, enquiryType, category, categoryIn, categoryNotIn, product, service,
                null, null, noGpsPin, "id", "desc", page, 20);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("items", result.getContent().stream().map(this::leadSummary).toList());
        m.put("total", result.getTotalElements());
        m.put("hasMore", result.hasNext());
        return m;
    }

    /**
     * Creates a lead from the field. The employee owns it (lead_owner_id) so it shows up under
     * "My Leads"; status is forced to New for the manager-review workflow and conversion is never
     * exposed here. Only a safe subset of fields is accepted from the body.
     */
    @LogActivity(module = "EMPLOYEE_PORTAL", action = "LEAD_CREATE")
    @Transactional
    public Map<String, Object> createLead(User currentUser, Map<String, Object> body) {
        requireEmployee(currentUser);
        return leadSummary(createLeadFromForm(currentUser, body, "Employee"));
    }

    /**
     * Builds and saves a lead from the mobile Add Lead form body (the safe field subset), owned by
     * {@code currentUser}, and attaches any photos / voice notes in {@code documents}. Shared by the
     * portal's own Add Lead and the call-recording follow-up task.
     */
    @Transactional
    public Lead createLeadFromForm(User currentUser, Map<String, Object> body, String leadSource) {
        String name = trimToNull((String) body.get("name"));
        if (name == null) {
            throw new IllegalArgumentException("Customer / lead name is required.");
        }
        Lead lead = new Lead();
        lead.setName(name);
        lead.setMobileNumber(trimToNull((String) body.get("mobileNumber")));
        lead.setEmail(trimToNull((String) body.get("email")));
        lead.setAddress(trimToNull((String) body.get("address")));
        lead.setCity(trimToNull((String) body.get("city")));
        lead.setRequirementCategory(trimToNull((String) body.get("requirementCategory")));
        lead.setRequirementProduct(trimToNull((String) body.get("requirementProduct")));
        lead.setEnquiryType(trimToNull((String) body.get("enquiryType")));
        lead.setRequirementService(trimToNull((String) body.get("requirementService")));
        lead.setRequirementOther(trimToNull((String) body.get("requirementOther")));
        lead.setRating(asInteger(body.get("rating")));
        lead.setCustomerRequirements(trimToNull((String) body.get("requirement")));
        lead.setRemarks(trimToNull((String) body.get("notes")));
        lead.setEstimatedBudget(asDecimal(body.get("estimatedBudget")));
        LocalDate visit = asDate(body.get("preferredVisitDate"));
        if (visit != null) {
            lead.setSiteVisitDate(visit);
            lead.setSiteVisitRequired(true);
        }
        // The full admin "New Lead" form is used here too — every field it can send, except the team
        // assignment, status and conversion, which stay with the office.
        if (lead.getCustomerRequirements() == null) lead.setCustomerRequirements(trimToNull((String) body.get("projectDescription")));
        lead.setProjectDescription(trimToNull((String) body.get("projectDescription")));
        lead.setLandmark(trimToNull((String) body.get("landmark")));
        lead.setPincode(trimToNull((String) body.get("pincode")));
        lead.setDistrict(trimToNull((String) body.get("district")));
        lead.setState(trimToNull((String) body.get("state")));
        lead.setWhatsappNumber(trimToNull((String) body.get("whatsappNumber")));
        lead.setAlternateMobile(trimToNull((String) body.get("alternateMobile")));
        lead.setCompanyName(trimToNull((String) body.get("companyName")));
        lead.setContactPerson(trimToNull((String) body.get("contactPerson")));
        lead.setGstNumber(trimToNull((String) body.get("gstNumber")));
        lead.setSiteAddress(trimToNull((String) body.get("siteAddress")));
        lead.setPropertyType(trimToNull((String) body.get("propertyType")));
        lead.setCurrentConstructionStage(trimToNull((String) body.get("currentConstructionStage")));
        lead.setFloorCount(asInteger(body.get("floorCount")));
        lead.setAreaSqft(asDecimal(body.get("areaSqft")));
        lead.setPreferredMaterial(trimToNull((String) body.get("preferredMaterial")));
        lead.setPreferredDesignStyle(trimToNull((String) body.get("preferredDesignStyle")));
        lead.setRoomsRequired(trimToNull((String) body.get("roomsRequired")));
        lead.setSpecialRequests(trimToNull((String) body.get("specialRequests")));
        String priority = trimToNull((String) body.get("priority"));
        if (priority != null) lead.setPriority(priority);
        String temperature = trimToNull((String) body.get("leadTemperature"));
        if (temperature != null) lead.setLeadTemperature(temperature);
        lead.setLeadType(trimToNull((String) body.get("leadType")));
        lead.setExpectedProjectValue(asDecimal(body.get("expectedProjectValue")));
        lead.setExpectedStartDate(asDate(body.get("expectedStartDate")));
        lead.setExpectedEndDate(asDate(body.get("expectedEndDate")));
        lead.setNextFollowUpDate(asDate(body.get("nextFollowUpDate")));
        String followUpTime = trimToNull((String) body.get("nextFollowUpTime"));
        if (lead.getNextFollowUpDate() != null && followUpTime != null) {
            lead.setNextFollowUpTime(java.time.LocalTime.parse(followUpTime.length() == 5 ? followUpTime + ":00" : followUpTime));
        }
        lead.setReferralType(trimToNull((String) body.get("referralType")));
        lead.setReferrerName(trimToNull((String) body.get("referrerName")));
        lead.setReferrerContact(trimToNull((String) body.get("referrerContact")));
        lead.setReferralNotes(trimToNull((String) body.get("referralNotes")));
        lead.setStatus("New");
        lead.setLeadSource(trimToNull((String) body.get("leadSource")) != null ? trimToNull((String) body.get("leadSource")) : leadSource);
        lead.setLeadOwner(currentUser);
        Lead saved = leadService.createLead(lead, currentUser);
        // Attach any photos / voice notes captured on the form as LeadDocuments, so they travel
        // to the project on conversion (copyLeadDocumentsToProject reads lead documents).
        Object docs = body.get("documents");
        if (docs instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> dm)) continue;
                String fileUrl = trimToNull((String) dm.get("fileUrl"));
                if (fileUrl == null) continue;
                LeadDocument doc = new LeadDocument();
                doc.setFileUrl(fileUrl);
                String fileName = trimToNull((String) dm.get("fileName"));
                doc.setFileName(fileName != null ? fileName : "attachment");
                doc.setDocumentType(trimToNull((String) dm.get("documentType")));
                doc.setCategory(trimToNull((String) dm.get("category")));
                try {
                    leadService.addDocument(saved.getId(), doc, currentUser);
                } catch (Exception e) {
                    // A bad attachment must never lose the lead the employee just filed.
                }
            }
        }
        return saved;
    }

    private Map<String, Object> leadSummary(Lead l) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", l.getId());
        m.put("leadNumber", l.getLeadNumber());
        m.put("name", l.getName());
        m.put("mobileNumber", l.getMobileNumber());
        m.put("alternateMobile", l.getAlternateMobile());
        m.put("ownerName", l.getLeadOwner() != null ? l.getLeadOwner().getName() : null);
        m.put("email", l.getEmail());
        m.put("city", l.getCity());
        m.put("address", l.getAddress());
        m.put("siteAddress", l.getSiteAddress());
        m.put("googleMapLocation", l.getGoogleMapLocation());
        m.put("status", l.getStatus());
        m.put("stage", l.getStage());
        m.put("requirementCategory", l.getRequirementCategory());
        m.put("requirementProduct", l.getRequirementProduct());
        m.put("enquiryType", l.getEnquiryType());
        m.put("requirementService", l.getRequirementService());
        m.put("requirementOther", l.getRequirementOther());
        m.put("estimatedBudget", l.getEstimatedBudget());
        m.put("siteVisitDate", l.getSiteVisitDate());
        m.put("createdAt", l.getCreatedAt());
        // Extras for the My Leads redesign: conversion stats, richer cards, and the detail view.
        m.put("isConverted", Boolean.TRUE.equals(l.getIsConverted()));
        m.put("rating", l.getRating());
        m.put("leadTemperature", l.getLeadTemperature());
        m.put("nextFollowUpDate", l.getNextFollowUpDate());
        m.put("nextFollowUpTime", l.getNextFollowUpTime());
        m.put("address", l.getAddress());
        m.put("requirement", l.getCustomerRequirements());
        m.put("notes", l.getRemarks());
        return m;
    }

    private static Long asLong(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return Long.valueOf(String.valueOf(v));
    }

    private static java.math.BigDecimal asDecimal(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return new java.math.BigDecimal(String.valueOf(v));
    }

    private static Integer asInteger(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return new java.math.BigDecimal(String.valueOf(v).trim()).intValue();
    }

    private static LocalDate asDate(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return LocalDate.parse(String.valueOf(v));
    }

    private static Integer asInt(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return Integer.valueOf(String.valueOf(v));
    }

    /** Notifies the project's manager (if any) AND all admins about an employee portal action. */
    private void notifyManagementFor(Project project, User actor, String title, String message, String type, String link) {
        if (project != null && project.getProjectManager() != null) {
            notificationService.dispatch(title, message, type, project.getProjectManager().getId(), link);
        }
        notificationService.dispatchToAdmins(title, message, type, link, actor != null ? actor.getId() : null);
    }

    // =====================================================================
    // Manpower Requests (net-new — self-scoped)
    // =====================================================================

    public List<ManpowerRequest> getMyManpowerRequests(User currentUser) {
        requireEmployee(currentUser);
        return manpowerRequestRepository.findByRequestedByIdAndIsDeletedFalseOrderByIdDesc(currentUser.getId());
    }

    @LogActivity(module = "EMPLOYEE_PORTAL", action = "MANPOWER_REQUEST_CREATE")
    @Transactional
    public ManpowerRequest createManpowerRequest(User currentUser, Map<String, Object> body) {
        requireEmployee(currentUser);
        Integer required = asInt(body.get("requiredWorkers"));
        if (required == null || required <= 0) {
            throw new IllegalArgumentException("Required workers must be at least 1.");
        }
        ManpowerRequest r = new ManpowerRequest();
        r.setRequestNumber("MPR-" + System.currentTimeMillis());
        r.setRequestedBy(currentUser);
        Long projectId = asLong(body.get("projectId"));
        if (projectId != null) r.setProject(projectRepository.findById(projectId).orElseThrow());
        Long taskId = asLong(body.get("taskId"));
        if (taskId != null) r.setTask(taskRepository.findById(taskId).orElseThrow());
        r.setCurrentWorkers(asInt(body.get("currentWorkers")));
        r.setRequiredWorkers(required);
        r.setSkillRequired(trimToNull((String) body.get("skillRequired")));
        r.setReason(trimToNull((String) body.get("reason")));
        r.setPriority(trimToNull((String) body.get("priority")));
        r.setRequiredDate(asDate(body.get("requiredDate")));
        r.setStatus("PENDING");
        ManpowerRequest saved = manpowerRequestRepository.save(r);
        notifyManagementFor(saved.getProject(), currentUser, "Manpower Request",
                saved.getRequestNumber() + " raised by " + currentUser.getName(),
                "MANPOWER_REQUEST", "/projects");
        return saved;
    }

    // =====================================================================
    // Daily Reports (net-new — self-scoped)
    // =====================================================================

    public List<DailyReport> getMyDailyReports(User currentUser) {
        requireEmployee(currentUser);
        return dailyReportRepository.findByEmployeeIdAndIsDeletedFalseOrderByReportDateDescIdDesc(currentUser.getId());
    }

    @LogActivity(module = "EMPLOYEE_PORTAL", action = "DAILY_REPORT_CREATE")
    @Transactional
    @SuppressWarnings("unchecked")
    public DailyReport createDailyReport(User currentUser, Map<String, Object> body) {
        requireEmployee(currentUser);
        DailyReport report = new DailyReport();
        report.setEmployee(currentUser);
        LocalDate date = asDate(body.get("reportDate"));
        report.setReportDate(date != null ? date : LocalDate.now());
        Long projectId = asLong(body.get("projectId"));
        if (projectId != null) report.setProject(projectRepository.findById(projectId).orElseThrow());
        Long taskId = asLong(body.get("taskId"));
        if (taskId != null) report.setTask(taskRepository.findById(taskId).orElseThrow());
        Long leadId = asLong(body.get("leadId"));
        if (leadId != null) report.setLead(leadRepository.findById(leadId).orElseThrow());
        report.setTodaysWork(trimToNull((String) body.get("todaysWork")));
        report.setHoursWorked(asDecimal(body.get("hoursWorked")));
        report.setCompletedWork(trimToNull((String) body.get("completedWork")));
        report.setPendingWork(trimToNull((String) body.get("pendingWork")));
        report.setProblems(trimToNull((String) body.get("problems")));
        report.setMaterialUsed(trimToNull((String) body.get("materialUsed")));
        report.setMaterialRequired(trimToNull((String) body.get("materialRequired")));
        report.setRemarks(trimToNull((String) body.get("remarks")));
        report.setCashCollected(asDecimal(body.get("cashCollected")));
        report.setCashPaymentMethod(trimToNull((String) body.get("cashPaymentMethod")));
        report.setCashReference(trimToNull((String) body.get("cashReference")));
        report.setStatus("SUBMITTED");

        List<Map<String, Object>> media = (List<Map<String, Object>>) body.get("media");
        if (media != null) {
            for (Map<String, Object> m : media) {
                String url = trimToNull((String) m.get("fileUrl"));
                if (url == null) continue;
                DailyReportMedia item = new DailyReportMedia();
                item.setReport(report);
                item.setMediaType(m.get("mediaType") != null ? String.valueOf(m.get("mediaType")) : "PHOTO");
                item.setFileUrl(url);
                item.setCaption(trimToNull((String) m.get("caption")));
                report.getMedia().add(item);
            }
        }
        DailyReport saved = dailyReportRepository.save(report);

        // Cash collected on site → a PENDING_APPROVAL customer payment finance can confirm.
        if (saved.getCashCollected() != null && saved.getCashCollected().signum() > 0
                && saved.getProject() != null && saved.getProject().getCustomer() != null) {
            try {
                CustomerPayment payment = new CustomerPayment();
                payment.setCustomer(saved.getProject().getCustomer());
                payment.setProject(saved.getProject());
                payment.setAmount(saved.getCashCollected());
                payment.setPaymentType("PARTIAL");
                payment.setStatus("PENDING_APPROVAL");
                payment.setPaymentDate(saved.getReportDate() != null ? saved.getReportDate() : LocalDate.now());
                payment.setPaymentMethod(saved.getCashPaymentMethod() != null ? saved.getCashPaymentMethod() : "CASH");
                payment.setReferenceNumber(saved.getCashReference());
                payment.setCollectedBy(currentUser);
                payment.setRemarks("Collected on site — daily report " + saved.getReportDate()
                        + " by " + currentUser.getName());
                CustomerPayment savedPayment = financeService.recordPayment(payment, currentUser);
                saved.setCashPaymentId(savedPayment.getId());
                saved = dailyReportRepository.save(saved);
            } catch (RuntimeException ex) {
                // Never fail the report over the payment; log and move on.
                LOG.warn("Daily-report cash payment failed: " + ex.getMessage());
            }
        }

        // Surface the report where the work lives: a project timeline entry and/or a lead activity,
        // so it shows on the Project Command Center and the Lead profile alongside the HR view.
        if (saved.getProject() != null) {
            ProjectActivityLog log = new ProjectActivityLog();
            log.setProject(saved.getProject());
            log.setUser(currentUser);
            log.setRole("Employee");
            log.setDescription(currentUser.getName() + " submitted a daily report for " + saved.getReportDate()
                    + (saved.getTodaysWork() != null ? " — " + saved.getTodaysWork() : ""));
            projectActivityLogRepository.save(log);
        }
        // A project's report already reaches the lead's timeline through the project entry above.
        if (saved.getLead() != null && saved.getProject() == null) {
            leadService.logActivity(saved.getLead(), "DAILY_REPORT",
                    currentUser.getName() + " submitted a daily report for " + saved.getReportDate()
                            + (saved.getTodaysWork() != null ? " — " + saved.getTodaysWork() : ""),
                    currentUser);
        }

        notifyManagementFor(saved.getProject(), currentUser, "Daily Report",
                currentUser.getName() + " submitted a report for " + saved.getReportDate(),
                "DAILY_REPORT", saved.getLead() != null ? "/leads/" + saved.getLead().getId()
                        : (saved.getProject() != null ? "/projects/" + saved.getProject().getId() : "/workforce/daily-reports"));
        return saved;
    }

    // =====================================================================
    // Personal Reminders — "Task Management" (net-new, private to the user)
    // =====================================================================

    public List<PersonalReminder> getMyReminders(User currentUser) {
        requireEmployee(currentUser);
        return personalReminderRepository
                .findByOwnerIdAndIsDeletedFalseOrderByStatusAscDueDateAscIdDesc(currentUser.getId());
    }

    @Transactional
    public PersonalReminder createReminder(User currentUser, Map<String, Object> body) {
        requireEmployee(currentUser);
        String title = trimToNull((String) body.get("title"));
        if (title == null) {
            throw new IllegalArgumentException("Reminder title is required.");
        }
        PersonalReminder r = new PersonalReminder();
        r.setOwner(currentUser);
        r.setTitle(title);
        r.setNotes(trimToNull((String) body.get("notes")));
        r.setDueDate(asDate(body.get("dueDate")));
        r.setPriority(trimToNull((String) body.get("priority")));
        r.setStatus("PENDING");
        return personalReminderRepository.save(r);
    }

    private PersonalReminder requireOwnReminder(User currentUser, Long id) {
        requireEmployee(currentUser);
        PersonalReminder r = personalReminderRepository.findById(id)
                .orElseThrow(() -> new IllegalStateException("Reminder not found."));
        if (r.getOwner() == null || !r.getOwner().getId().equals(currentUser.getId()) || Boolean.TRUE.equals(r.getIsDeleted())) {
            throw new IllegalStateException("This reminder does not belong to you.");
        }
        return r;
    }

    @Transactional
    public PersonalReminder toggleReminder(User currentUser, Long id) {
        PersonalReminder r = requireOwnReminder(currentUser, id);
        if ("DONE".equals(r.getStatus())) {
            r.setStatus("PENDING");
            r.setCompletedAt(null);
        } else {
            r.setStatus("DONE");
            r.setCompletedAt(java.time.LocalDateTime.now());
        }
        return personalReminderRepository.save(r);
    }

    @Transactional
    public void deleteReminder(User currentUser, Long id) {
        PersonalReminder r = requireOwnReminder(currentUser, id);
        r.setIsDeleted(true);
        r.setDeletedAt(java.time.LocalDateTime.now());
        personalReminderRepository.save(r);
    }

    // =====================================================================
    // Helpers
    // =====================================================================

    private int leaveDaysTaken(Long employeeId, int year) {
        return leaveRequestRepository.findByEmployeeIdAndStatus(employeeId, "APPROVED").stream()
                .filter(l -> l.getStartDate() != null && l.getStartDate().getYear() == year)
                .mapToInt(l -> (int) (l.getStartDate().datesUntil(l.getEndDate().plusDays(1)).count()))
                .sum();
    }

    private int leaveBalanceRemaining(Long employeeId, int year) {
        return Math.max(0, DEFAULT_ANNUAL_LEAVE - leaveDaysTaken(employeeId, year));
    }

    /** A rough completeness score over the fields an employee is expected to keep current. */
    private int profileCompletion(Employee e) {
        int total = 10, filled = 0;
        if (notBlank(e.getFirstName())) filled++;
        if (notBlank(e.getEmail())) filled++;
        if (notBlank(e.getPhone())) filled++;
        if (notBlank(e.getProfilePhotoUrl())) filled++;
        if (e.getDepartment() != null) filled++;
        if (notBlank(e.getDesignation())) filled++;
        if (notBlank(e.getEmergencyContactPhone())) filled++;
        if (notBlank(e.getBankAccount())) filled++;
        if (notBlank(e.getPfNumber())) filled++;
        if (e.getDateOfJoining() != null) filled++;
        return (int) Math.round(filled * 100.0 / total);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
