package com.arudra.crm.service;

import com.arudra.crm.entity.*;
import com.arudra.crm.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ProjectService {

    @Autowired private com.arudra.crm.repository.ProjectWorkLineRepository workLineRepository;
    @Autowired private TeamSummaryService teamSummaryService;
    @Autowired private TimelineService timelineService;
    @Autowired @org.springframework.context.annotation.Lazy private ProjectWorkService projectWorkService;
    @Autowired @org.springframework.context.annotation.Lazy private EmployeeTaskService employeeTaskService;
    @Autowired @org.springframework.context.annotation.Lazy private SmartAssignmentService smartAssignmentService;

    @Autowired
    private ProjectRepository projectRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProjectCompletionService projectCompletionService;
    
    @Autowired
    private ProjectStageRepository stageRepository;
    
    @Autowired
    private ProjectDailyLogRepository dailyLogRepository;
    
    @Autowired
    private ProjectQualityCheckRepository qualityCheckRepository;
    
    @Autowired
    private ProjectCustomerApprovalRepository approvalRepository;
    
    @Autowired
    private ProjectActivityLogRepository activityLogRepository;
    
    @Autowired
    private ProjectIssueRepository issueRepository;
    
    @Autowired
    private ProjectRiskRepository riskRepository;
    
    @Autowired
    private ProjectDocumentRepository documentRepository;
    
    @Autowired
    private ProjectPaymentRepository paymentRepository;

    @Autowired
    private SiteVisitRepository siteVisitRepository;

    @Autowired
    private SiteVisitAssignmentRepository siteVisitAssignmentRepository;

    @Autowired
    private ProjectPhaseRepository phaseRepository;

    @Autowired
    private ProjectRoomRepository roomRepository;

    @Autowired
    private ProjectRoomItemRepository roomItemRepository;

    @Autowired
    private ProjectItemProgressLogRepository itemProgressLogRepository;

    @Autowired
    private WorkforceResourceService workforceResourceService;

    /** Source of the room's type/structure — BoqItem only carries the room name. */
    @Autowired
    private MeasurementRoomRepository measurementRoomRepository;

    @Autowired
    private com.arudra.crm.repository.MeasurementRepository measurementRepository;

    @Autowired
    private com.arudra.crm.repository.CustomerPaymentRepository customerPaymentRepository;

    @Autowired
    private ProjectMaterialRequirementRepository materialRequirementRepository;

    @Autowired
    private ProjectDailyLogEmployeeRepository dailyLogEmployeeRepository;

    @Autowired
    private ProjectDailyLogMaterialRepository dailyLogMaterialRepository;

    @Autowired
    private ProjectDailyLogMediaRepository dailyLogMediaRepository;

    @Autowired
    private TaskRepository taskRepository;

    @Autowired
    private TaskLifecycleService taskLifecycle;

    @Autowired
    private TaskChecklistService taskChecklistService;

    @Autowired
    private ContractorRepository contractorRepository;

    @Autowired
    private ContractorProjectRepository contractorProjectRepository;

    @Autowired
    private ProjectTeamRepository projectTeamRepository;

    @Autowired
    private BoqPhaseRepository boqPhaseRepository;

    @Autowired
    private BoqItemRepository boqItemRepository;

    @Autowired
    private BoqItemMaterialRepository boqItemMaterialRepository;

    @Autowired
    private QuotationRepository quotationRepository;

    @Autowired
    private TaskAssignmentRepository taskAssignmentRepository;

    @Autowired
    private PurchaseOrderRepository purchaseOrderRepository;

    @Autowired
    private PurchaseOrderItemRepository purchaseOrderItemRepository;

    @Autowired
    private InvoiceRepository invoiceRepository;

    @Autowired
    private NotificationService notificationService;

    /** Lazy: PayrollService sits on a wide dependency graph; this keeps ProjectService out of any startup cycle. */
    @Autowired
    @org.springframework.context.annotation.Lazy
    private PayrollService payrollService;

    @Autowired
    private org.springframework.context.ApplicationEventPublisher eventPublisher;

    @Autowired
    private InventoryService inventoryService;

    @Autowired
    private com.arudra.crm.repository.InventoryTransactionRepository inventoryTransactionRepository;

    @Autowired
    private com.arudra.crm.repository.ProductRepository productRepository;

    @Autowired
    private com.arudra.crm.repository.ProjectReviewRepository projectReviewRepository;

    @Autowired
    private com.arudra.crm.repository.TaskMaterialUsageRepository taskMaterialUsageRepository;

    // ---- Public tracking link (share token) ----

    /** Ensures the project has a share token (older rows may predate the column) and returns it. */
    public Project ensureShareToken(Long id) {
        Project p = getProjectById(id);
        if (p.getShareToken() == null || p.getShareToken().isBlank()) {
            p.setShareToken(java.util.UUID.randomUUID().toString().replace("-", ""));
            p = projectRepository.save(p);
        }
        return p;
    }

    /** Rotates the token, invalidating any previously-shared tracking link. */
    public Project regenerateShareToken(Long id) {
        Project p = getProjectById(id);
        p.setShareToken(java.util.UUID.randomUUID().toString().replace("-", ""));
        return projectRepository.save(p);
    }

    /** Turns public tracking on/off without changing the token. */
    public Project setTrackingEnabled(Long id, boolean enabled) {
        Project p = getProjectById(id);
        p.setTrackingEnabled(enabled);
        return projectRepository.save(p);
    }

    public java.util.List<ProjectReview> getReviews(Long projectId) {
        return projectReviewRepository.findByProjectIdAndIsDeletedFalseOrderByCreatedAtDesc(projectId);
    }

    public void setReviewStatus(Long reviewId, String status) {
        ProjectReview r = projectReviewRepository.findById(reviewId)
                .orElseThrow(() -> new IllegalArgumentException("Review not found"));
        r.setStatus("HIDDEN".equalsIgnoreCase(status) ? "HIDDEN" : "APPROVED");
        projectReviewRepository.save(r);
    }

    // Status buckets for the Projects portfolio tabs. A project's raw status is mapped into one
    // of these groups; anything not listed (e.g. CANCELLED) shows only under "All".
    private static final java.util.List<String> STATUS_NEW = java.util.List.of("PLANNING", "PENDING", "APPROVED");
    private static final java.util.List<String> STATUS_IN_PROGRESS = java.util.List.of("RUNNING");
    private static final java.util.List<String> STATUS_ON_HOLD = java.util.List.of("PAUSED", "ON_HOLD");
    private static final java.util.List<String> STATUS_COMPLETED = java.util.List.of("COMPLETED", "CLOSED");

    /** One status segment's projects (cat "" = all), matching the Projects page tabs. */
    private Page<Project> queryCategory(String cat, String s, PageRequest pageRequest) {
        Page<Project> result;
        switch (cat) {
            case "NEW":
                result = projectRepository.findByStatusCategory(STATUS_NEW, s, pageRequest);
                break;
            case "IN_PROGRESS":
                result = projectRepository.findByStatusCategory(STATUS_IN_PROGRESS, s, pageRequest);
                break;
            case "ON_HOLD":
                result = projectRepository.findByStatusCategory(STATUS_ON_HOLD, s, pageRequest);
                break;
            case "COMPLETED":   // finished but still money to collect
            case "FULLY_PAID": { // finished and nothing left to collect
                java.util.Set<Long> owing = completedPending().keySet();
                boolean wantOwing = "COMPLETED".equals(cat);
                List<Project> matching = projectRepository.findByStatusCategory(STATUS_COMPLETED, s,
                        PageRequest.of(0, Integer.MAX_VALUE, pageRequest.getSort())).getContent().stream()
                        .filter(p -> owing.contains(p.getId()) == wantOwing).toList();
                int from = (int) Math.min(pageRequest.getOffset(), matching.size());
                int to = Math.min(from + pageRequest.getPageSize(), matching.size());
                result = new org.springframework.data.domain.PageImpl<>(matching.subList(from, to), pageRequest, matching.size());
                break;
            }
            case "UNASSIGNED":
                result = projectRepository.findUnassignedTeam(s, pageRequest);
                break;
            case "DELAYED":
                result = projectRepository.findDelayed(java.time.LocalDate.now(), s, pageRequest);
                break;
            default:
                result = s.isEmpty()
                        ? projectRepository.findAll(pageRequest)
                        : projectRepository.searchProjects(s, pageRequest);
        }
        return result;
    }

    /** Per tab: how many projects still have money to collect, and how much — drives the Pending card and badges. */
    public Map<String, Map<String, Object>> pendingSummary() {
        Map<Long, BigDecimal> owing = allPending();
        PageRequest everything = PageRequest.of(0, Integer.MAX_VALUE, Sort.by("id").descending());
        Map<String, String> tabs = new java.util.LinkedHashMap<>();
        tabs.put("all", ""); tabs.put("new", "NEW"); tabs.put("inProgress", "IN_PROGRESS"); tabs.put("completed", "COMPLETED"); tabs.put("fullyPaid", "FULLY_PAID");
        tabs.put("onHold", "ON_HOLD"); tabs.put("unassigned", "UNASSIGNED"); tabs.put("delayed", "DELAYED");
        Map<String, Map<String, Object>> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> e : tabs.entrySet()) {
            long count = 0;
            BigDecimal amount = BigDecimal.ZERO;
            for (Project p : queryCategory(e.getValue(), "", everything).getContent()) {
                BigDecimal owed = owing.get(p.getId());
                if (owed != null) { count++; amount = amount.add(owed); }
            }
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("count", count);
            m.put("amount", amount);
            out.put(e.getKey(), m);
        }
        return out;
    }

    /**
     * Portfolio listing with optional segmentation. {@code category} is one of NEW, IN_PROGRESS,
     * COMPLETED, UNASSIGNED (team not assigned); anything else (or null) lists all projects.
     */
    public Page<Project> getProjects(String search, String category, int page, int size) {
        return getProjects(search, category, false, page, size);
    }

    /**
     * Same listing, optionally narrowed to projects that still have money to collect — so the Pending filter
     * combines with any status tab (e.g. Completed + pending).
     */
    public Page<Project> getProjects(String search, String category, boolean pendingOnly, int page, int size) {
        Sort sort = Sort.by("id").descending();
        String s = search == null ? "" : search.trim();
        String cat = category == null ? "" : category.trim().toUpperCase();
        if ("PENDING_COLLECTION".equals(cat)) { cat = ""; pendingOnly = true; }

        Page<Project> result;
        if (pendingOnly) {
            java.util.Set<Long> owing = allPending().keySet();
            List<Project> matching = queryCategory(cat, s, PageRequest.of(0, Integer.MAX_VALUE, sort)).getContent().stream()
                    .filter(p -> owing.contains(p.getId())).toList();
            int from = Math.min(page * size, matching.size());
            int to = Math.min(from + size, matching.size());
            result = new org.springframework.data.domain.PageImpl<>(matching.subList(from, to),
                    PageRequest.of(page, size, sort), matching.size());
        } else {
            result = queryCategory(cat, s, PageRequest.of(page, size, sort));
        }
        attachTaskTallies(result.getContent());
        attachOutstanding(result.getContent());
        attachWorkSummary(result.getContent());
        teamSummaryService.attachToProjects(result.getContent());
        return result;
    }

    /** Fills category / product names and the 3-stage state on each listed project. */
    @SuppressWarnings("unchecked")
    private void attachWorkSummary(List<Project> projects) {
        for (Project p : projects) {
            try {
                Map<String, Object> s = projectWorkService.portfolioSummary(p.getId());
                p.setWorkCategories((List<String>) s.get("categories"));
                p.setWorkProducts((List<String>) s.get("products"));
                String stage = (String) s.get("stage");
                if (stage != null && ("COMPLETED".equalsIgnoreCase(p.getStatus()) || "CLOSED".equalsIgnoreCase(p.getStatus()))) {
                    stage = "COMPLETED";
                }
                p.setWorkStage(stage);
            } catch (RuntimeException ignored) {
                // a bad work line must not break the whole portfolio list
            }
        }
    }

    /** Contract value (quotation grand total, else budget) minus verified customer payments, never below zero. */
    private BigDecimal unpaidShortfall(Project p) {
        BigDecimal value = p.getQuotation() != null && p.getQuotation().getGrandTotal() != null
                && p.getQuotation().getGrandTotal().signum() > 0 ? p.getQuotation().getGrandTotal() : p.getBudget();
        if (value == null) return BigDecimal.ZERO;
        BigDecimal paid = customerPaymentRepository.sumConfirmedForProject(p.getId());
        BigDecimal cut = p.getAgreedReduction() != null ? p.getAgreedReduction() : BigDecimal.ZERO;
        return value.subtract(cut).subtract(paid != null ? paid : BigDecimal.ZERO).max(BigDecimal.ZERO);
    }

    /**
     * Completed/closed projects that haven't been fully paid: project id → amount still to collect (the larger of
     * the issued-invoice balances and value minus verified payments, so marking a project complete without
     * collecting — or without invoicing — still surfaces it).
     */
    public Map<Long, BigDecimal> completedPending() {
        return pendingFor(projectRepository.findFinishedIds());
    }

    /** Every non-cancelled project that still has money to collect (quote value minus payments, or open invoices). */
    public Map<Long, BigDecimal> allPending() {
        List<Long> ids = projectRepository.findAll().stream()
                .filter(p -> !"CANCELLED".equalsIgnoreCase(p.getStatus())).map(Project::getId).toList();
        return pendingFor(ids);
    }

    /** What the customer still owes on one project (0 when settled). */
    public BigDecimal pendingOf(Long projectId) {
        return pendingFor(List.of(projectId)).getOrDefault(projectId, BigDecimal.ZERO);
    }

    private Map<Long, BigDecimal> pendingFor(List<Long> ids) {
        Map<Long, BigDecimal> out = new java.util.LinkedHashMap<>();
        if (ids.isEmpty()) return out;
        Map<Long, BigDecimal> owed = new java.util.HashMap<>();
        for (var inv : invoiceRepository.findByProjectIdIn(ids)) {
            if (Boolean.TRUE.equals(inv.getIsDeleted()) || inv.getProject() == null) continue;
            String st = String.valueOf(inv.getStatus()).toUpperCase();
            if (st.equals("PAID") || st.equals("CANCELLED") || st.equals("DRAFT")) continue;
            BigDecimal bal = inv.getBalanceDue() != null ? inv.getBalanceDue()
                    : (inv.getTotalAmount() != null ? inv.getTotalAmount() : BigDecimal.ZERO)
                        .subtract(inv.getAmountPaid() != null ? inv.getAmountPaid() : BigDecimal.ZERO);
            if (bal.signum() > 0) owed.merge(inv.getProject().getId(), bal, BigDecimal::add);
        }
        for (Project p : projectRepository.findAllById(ids)) {
            BigDecimal pending = owed.getOrDefault(p.getId(), BigDecimal.ZERO).max(unpaidShortfall(p));
            if (pending.signum() > 0) out.put(p.getId(), pending);
        }
        return out;
    }

    /** Fills outstandingAmount on each listed project from its live invoices (one query for the page). */
    private void attachOutstanding(List<Project> projects) {
        if (projects.isEmpty()) return;
        Map<Long, BigDecimal> owed = new java.util.HashMap<>();
        for (Project p : projects) owed.put(p.getId(), BigDecimal.ZERO);
        for (var inv : invoiceRepository.findByProjectIdIn(owed.keySet())) {
            if ("PAID".equalsIgnoreCase(inv.getStatus()) || "CANCELLED".equalsIgnoreCase(inv.getStatus())
                    || "DRAFT".equalsIgnoreCase(inv.getStatus())) continue;
            BigDecimal bal = inv.getBalanceDue() != null ? inv.getBalanceDue()
                    : (inv.getTotalAmount() != null ? inv.getTotalAmount() : BigDecimal.ZERO)
                        .subtract(inv.getAmountPaid() != null ? inv.getAmountPaid() : BigDecimal.ZERO);
            if (bal.signum() > 0) owed.merge(inv.getProject().getId(), bal, BigDecimal::add);
        }
        for (Project p : projects) {
            BigDecimal pending = owed.get(p.getId());
            if (!"CANCELLED".equalsIgnoreCase(p.getStatus())) pending = pending.max(unpaidShortfall(p));
            p.setOutstandingAmount(pending);
        }
        for (Project p : projects) {
            p.setProjectValue(p.getQuotation() != null && p.getQuotation().getGrandTotal() != null
                    ? p.getQuotation().getGrandTotal() : p.getBudget());
        }
    }

    /** Fills taskTotal/taskDone on each project in one grouped query, so the portfolio Tasks column has real numbers. */
    private void attachTaskTallies(List<Project> projects) {
        if (projects.isEmpty()) return;
        List<Long> ids = projects.stream().map(Project::getId).toList();
        Map<Long, long[]> tallies = new java.util.HashMap<>();
        for (Object[] row : taskRepository.tallyTasksByProjectIds(ids)) {
            Long pid = ((Number) row[0]).longValue();
            long total = row[1] == null ? 0 : ((Number) row[1]).longValue();
            long done = row[2] == null ? 0 : ((Number) row[2]).longValue();
            tallies.put(pid, new long[]{ total, done });
        }
        for (Project p : projects) {
            long[] t = tallies.getOrDefault(p.getId(), new long[]{ 0, 0 });
            p.setTaskTotal(t[0]);
            p.setTaskDone(t[1]);
        }
    }

    /** Counts behind each Projects-page tab, so the badges stay accurate regardless of the current filter. */
    public Map<String, Long> getSegmentCounts() {
        Map<String, Long> counts = new java.util.LinkedHashMap<>();
        counts.put("all", projectRepository.count());
        counts.put("new", projectRepository.countByStatusCategory(STATUS_NEW));
        counts.put("inProgress", projectRepository.countByStatusCategory(STATUS_IN_PROGRESS));
        counts.put("onHold", projectRepository.countByStatusCategory(STATUS_ON_HOLD));
        long finished = projectRepository.countByStatusCategory(STATUS_COMPLETED);
        long finishedOwing = completedPending().size();
        counts.put("completed", finishedOwing);
        counts.put("fullyPaid", finished - finishedOwing);
        counts.put("unassigned", projectRepository.countUnassignedTeam());
        counts.put("delayed", projectRepository.countDelayed(java.time.LocalDate.now()));
        counts.put("pendingCollection", projectRepository.countWithOutstanding());
        return counts;
    }

    public Project getProjectById(Long id) {
        return projectRepository.findById(id).orElseThrow(() -> new RuntimeException("Project not found"));
    }
    
    @Transactional(readOnly = true)
    public Map<String, Object> getProjectDashboard(Long id) {
        Project project = getProjectById(id);
        
        List<ProjectStage> stages = stageRepository.findByProjectIdOrderByDueDateAsc(id);
        List<ProjectDailyLog> dailyLogs = dailyLogRepository.findByProjectIdOrderByLogDateDesc(id);
        List<ProjectQualityCheck> qualityChecks = qualityCheckRepository.findByProjectId(id);
        List<ProjectCustomerApproval> approvals = approvalRepository.findByProjectId(id);
        List<ProjectActivityLog> activityLogs = activityLogRepository.findByProjectIdOrderByTimeDesc(id);
        List<ProjectIssue> issues = issueRepository.findByProjectId(id);
        List<ProjectRisk> risks = riskRepository.findByProjectId(id);
        List<ProjectDocument> documents = documentRepository.findByProjectId(id);
        List<ProjectPayment> payments = paymentRepository.findByProjectId(id);
        
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("project", project);
        result.put("stages", stages);
        result.put("dailyLogs", dailyLogs);
        result.put("qualityChecks", qualityChecks);
        result.put("approvals", approvals);
        result.put("activityLogs", activityLogs);
        result.put("issues", issues);
        result.put("risks", risks);
        result.put("documents", documents);
        result.put("payments", payments);
        result.put("summary", buildHeaderSummary(project));
        return result;
    }

    /**
     * The project's work grouped by category (Wall, Windows, Curtains…), from the quotation lines.
     * Each line carries its progress from the matching execution work item (by BOQ line, then by
     * name). Projects without a quotation fall back to their work items grouped by item type.
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getWorkCategories(Long projectId) {
        Project project = getProjectById(projectId);
        List<ProjectRoomItem> workItems = roomItemRepository.findByRoomPhaseProjectId(projectId);
        Map<Long, ProjectRoomItem> byBoq = new java.util.HashMap<>();
        Map<String, ProjectRoomItem> byName = new java.util.HashMap<>();
        for (ProjectRoomItem w : workItems) {
            if (w.getBoqItemId() != null) byBoq.putIfAbsent(w.getBoqItemId(), w);
            if (w.getItemName() != null) byName.putIfAbsent(w.getItemName().trim().toLowerCase(), w);
        }

        Map<String, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        java.util.Set<Long> used = new java.util.HashSet<>();
        Quotation q = project.getQuotation();
        if (q != null && q.getItems() != null) {
            q.getItems().stream()
                    .filter(qi -> !Boolean.TRUE.equals(qi.getIsDeleted()))
                    .sorted(java.util.Comparator.comparing((QuotationItem qi) -> qi.getItemOrder() == null ? 0 : qi.getItemOrder()))
                    .forEach(qi -> {
                        ProjectRoomItem w = qi.getBoqItemId() != null ? byBoq.get(qi.getBoqItemId()) : null;
                        if (w == null && qi.getItemName() != null) w = byName.get(qi.getItemName().trim().toLowerCase());
                        if (w != null) used.add(w.getId());
                        Map<String, Object> line = new LinkedHashMap<>();
                        line.put("name", qi.getItemName());
                        line.put("description", firstNonBlank(qi.getColor(), qi.getSpecification(), qi.getRoomName()));
                        line.put("quantity", qi.getQuantity());
                        line.put("unit", qi.getUnit());
                        line.put("amount", qi.getTotalAmount());
                        line.put("workItemId", w != null ? w.getId() : null);
                        line.put("progress", w != null && w.getProgress() != null ? w.getProgress() : 0);
                        line.put("status", w != null ? w.getStatus() : null);
                        String cat = firstNonBlank(qi.getCategory());
                        groups.computeIfAbsent(cat != null ? cat : "Other", k -> new java.util.ArrayList<>()).add(line);
                    });
        }
        // Work items not tied to a quotation line (or no quotation at all): group by item type.
        for (ProjectRoomItem w : workItems) {
            if (used.contains(w.getId())) continue;
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("name", w.getItemName());
            line.put("description", w.getRoom() != null ? w.getRoom().getRoomName() : null);
            line.put("quantity", w.getQuantity());
            line.put("unit", w.getUnit());
            line.put("amount", null);
            line.put("workItemId", w.getId());
            line.put("progress", w.getProgress() == null ? 0 : w.getProgress());
            line.put("status", w.getStatus());
            String type = w.getItemType() == null || w.getItemType().isBlank() ? "Other"
                    : w.getItemType().substring(0, 1).toUpperCase() + w.getItemType().substring(1).toLowerCase().replace('_', ' ');
            groups.computeIfAbsent(type, k -> new java.util.ArrayList<>()).add(line);
        }

        List<Map<String, Object>> out = new java.util.ArrayList<>();
        groups.forEach((cat, lines) -> {
            int pct = (int) Math.round(lines.stream().mapToInt(l -> (Integer) l.get("progress")).average().orElse(0));
            BigDecimal amount = lines.stream().map(l -> (BigDecimal) l.get("amount")).filter(java.util.Objects::nonNull)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("category", cat);
            g.put("itemCount", lines.size());
            g.put("doneCount", lines.stream().filter(l -> (Integer) l.get("progress") >= 100).count());
            g.put("progress", pct);
            g.put("amount", amount);
            g.put("trackable", lines.stream().anyMatch(l -> l.get("workItemId") != null));
            g.put("items", lines);
            out.add(g);
        });
        return out;
    }

    /** Stage-2 handover stages; every other stage (Stitching, Shipping, Manufacturing, custom…) is stage 1. */
    private static boolean isInstallStage(String stage) {
        return stage != null && (stage.equalsIgnoreCase("Installation") || stage.equalsIgnoreCase("Fitting"));
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank()) return v.trim();
        return null;
    }

    /**
     * The project header's at-a-glance block: who the customer is and how to reach them, who brought
     * the lead in, what was sold, and where the job is in the 3-stage journey
     * (1 Production → 2 Installation & Fitting → 3 Handover & Review).
     */
    private Map<String, Object> buildHeaderSummary(Project project) {
        Map<String, Object> s = new LinkedHashMap<>();
        Customer c = project.getCustomer();
        Lead lead = project.getLead();

        String phone = firstNonBlank(c != null ? c.getPhone() : null, lead != null ? lead.getMobileNumber() : null);
        String whatsapp = firstNonBlank(c != null ? c.getWhatsappNumber() : null, lead != null ? lead.getWhatsappNumber() : null, phone);
        String city = firstNonBlank(c != null ? c.getCity() : null, lead != null ? lead.getCity() : null);
        s.put("customerName", firstNonBlank(c != null ? c.getName() : null, lead != null ? lead.getName() : null, project.getProjectName()));
        s.put("phone", phone);
        s.put("whatsapp", whatsapp);
        s.put("whatsappSameAsPhone", phone != null && whatsapp != null
                && whatsapp.replaceAll("\\D", "").endsWith(phone.replaceAll("\\D", "")));
        s.put("city", city);
        String address = firstNonBlank(project.getPropertyAddress(), c != null ? c.getSiteAddress() : null,
                c != null ? c.getBillingAddress() : null);
        s.put("address", address);

        // Navigation: a saved map link wins, then pinned coordinates, then an address search.
        String mapUrl = null;
        if (c != null && c.getGoogleMapLocation() != null && c.getGoogleMapLocation().startsWith("http")) {
            mapUrl = c.getGoogleMapLocation();
        } else if (c != null && c.getLatitude() != null && c.getLongitude() != null) {
            mapUrl = "https://www.google.com/maps/dir/?api=1&destination=" + c.getLatitude() + "," + c.getLongitude();
        } else {
            String q = address != null ? address + (city != null ? ", " + city : "") : city;
            if (q != null) mapUrl = "https://www.google.com/maps/dir/?api=1&destination="
                    + java.net.URLEncoder.encode(q, java.nio.charset.StandardCharsets.UTF_8);
        }
        s.put("mapUrl", mapUrl);

        // Employee who brought the lead in: its creator (when a real user), else owner / sales exec.
        String leadBy = null;
        if (lead != null) {
            String creator = lead.getCreatedBy();
            if (creator != null && !creator.isBlank() && !"system".equalsIgnoreCase(creator)) {
                leadBy = userRepository.findByEmail(creator).map(User::getName).orElse(null);
            }
            if (leadBy == null && lead.getLeadOwner() != null) leadBy = lead.getLeadOwner().getName();
            if (leadBy == null && lead.getAssignedSalesExecutive() != null) leadBy = lead.getAssignedSalesExecutive().getName();
        }
        s.put("leadBy", leadBy);

        // Employees handling the lead (assigned to its workflow tasks), de-duplicated in task order.
        java.util.Set<String> handlers = new java.util.LinkedHashSet<>();
        if (lead != null) {
            try {
                for (Map<String, Object> row : smartAssignmentService.tasksForLead(lead.getId())) {
                    Object as = row.get("assignees");
                    if (as instanceof List<?> list) {
                        for (Object o : list) {
                            if (o instanceof Map<?, ?> m && m.get("name") != null) handlers.add(String.valueOf(m.get("name")));
                        }
                    }
                }
            } catch (RuntimeException ignored) { /* header must still render */ }
        }
        s.put("leadHandlers", new java.util.ArrayList<>(handlers));

        // What was sold: categories + products from the quotation lines.
        java.util.Set<String> categories = new java.util.LinkedHashSet<>();
        java.util.Set<String> products = new java.util.LinkedHashSet<>();
        if (project.getQuotation() != null && project.getQuotation().getItems() != null) {
            for (QuotationItem qi : project.getQuotation().getItems()) {
                if (Boolean.TRUE.equals(qi.getIsDeleted())) continue;
                if (qi.getCategory() != null && !qi.getCategory().isBlank()) categories.add(qi.getCategory().trim());
                if (qi.getItemName() != null && !qi.getItemName().isBlank()) products.add(qi.getItemName().trim());
            }
        }
        if (categories.isEmpty()) {
            String fallback = firstNonBlank(project.getProjectCategory(), lead != null ? lead.getRequirementCategory() : null);
            if (fallback != null) {
                for (String name : fallback.split(",")) if (!name.isBlank()) categories.add(name.trim());
            }
        }
        s.put("categories", new java.util.ArrayList<>(categories));
        s.put("products", new java.util.ArrayList<>(products));

        // 3-stage journey, rolled up from the handover stage tasks.
        List<Task> stageTasks = taskRepository.findByProjectId(project.getId()).stream()
                .filter(t -> t.getStage() != null && !Boolean.TRUE.equals(t.getIsDeleted()))
                .toList();
        List<Map<String, Object>> journey = new java.util.ArrayList<>();
        if (projectWorkService.hasWorkLines(project.getId())) {
            // Category → Product tracked projects: Production = execution by category, Installation = install checklists.
            journey.addAll(workJourney(projectWorkService.getBoard(project.getId())));
        } else {
            journey.add(stageSummary(1, "Production", stageTasks.stream().filter(t -> !isInstallStage(t.getStage())).toList()));
            journey.add(stageSummary(2, "Installation & Fitting", stageTasks.stream().filter(t -> isInstallStage(t.getStage())).toList()));
        }

        List<ProjectReview> reviews = projectReviewRepository.findByProjectIdAndIsDeletedFalseOrderByCreatedAtDesc(project.getId());
        boolean handedOver = project.getHandoverDate() != null || "COMPLETED".equalsIgnoreCase(project.getStatus());
        Map<String, Object> s3 = new LinkedHashMap<>();
        s3.put("number", 3);
        s3.put("name", "Handover & Review");
        List<Map<String, Object>> s3Works = new java.util.ArrayList<>();
        s3Works.add(Map.of("name", "Handed over to customer", "progress", handedOver ? 100 : 0));
        s3Works.add(Map.of("name", "Customer review", "progress", reviews.isEmpty() ? 0 : 100));
        s3.put("works", s3Works);
        int s3Pct = (handedOver ? 50 : 0) + (reviews.isEmpty() ? 0 : 50);
        s3.put("progress", s3Pct);
        s3.put("status", s3Pct >= 100 ? "COMPLETED" : s3Pct > 0 ? "IN_PROGRESS" : "PENDING");
        s3.put("handoverDate", project.getHandoverDate());
        s3.put("reviewCount", reviews.size());
        java.util.OptionalDouble avg = reviews.stream().filter(r -> r.getRating() != null).mapToInt(ProjectReview::getRating).average();
        s3.put("avgRating", avg.isPresent() ? Math.round(avg.getAsDouble() * 10) / 10.0 : null);
        journey.add(s3);
        s.put("journey", journey);
        return s;
    }

    /** Journey stages 1–2 from the project work board (categories → execution / installation %). */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> workJourney(Map<String, Object> board) {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        Object[][] stages = {
                {1, "Production", board.get("categories"), "category", board.get("executionPercent")},
                {2, "Installation & Fitting", board.get("install"), "category", board.get("installationPercent")}};
        for (Object[] st : stages) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("number", st[0]);
            m.put("name", st[1]);
            List<Map<String, Object>> works = new java.util.ArrayList<>();
            for (Map<String, Object> c : (List<Map<String, Object>>) st[2]) {
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("name", c.get(st[3]));
                w.put("progress", c.get("percent"));
                works.add(w);
            }
            int pct = st[4] instanceof Number n ? n.intValue() : 0;
            m.put("works", works);
            m.put("progress", pct);
            m.put("status", !works.isEmpty() && pct >= 100 ? "COMPLETED" : pct > 0 ? "IN_PROGRESS" : "PENDING");
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> stageSummary(int number, String name, List<Task> tasks) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("number", number);
        m.put("name", name);
        List<Map<String, Object>> works = new java.util.ArrayList<>();
        int sum = 0;
        List<Task> sorted = tasks.stream()
                .sorted(java.util.Comparator.comparingInt((Task t) -> stageOrder(t.getStage()))
                        .thenComparing(t -> t.getId() == null ? 0L : t.getId()))
                .toList();
        for (Task t : sorted) {
            int p = t.getProgress() == null ? 0 : t.getProgress();
            sum += p;
            Map<String, Object> w = new LinkedHashMap<>();
            w.put("name", t.getTaskName());
            w.put("stage", t.getStage());
            w.put("progress", p);
            works.add(w);
        }
        int pct = tasks.isEmpty() ? 0 : Math.round((float) sum / tasks.size());
        m.put("works", works);
        m.put("progress", pct);
        m.put("status", !tasks.isEmpty() && pct >= 100 ? "COMPLETED" : pct > 0 ? "IN_PROGRESS" : "PENDING");
        return m;
    }

    /**
     * Standalone project creation is intentionally blocked: a Project must originate from an
     * approved Quotation (Measurement → BOQ → Quotation → Project), via
     * QuotationService.convertToProject — which saves through the repository directly, so this
     * guard only faces external API callers.
     */
    public Project createProject(Project project) {
        throw new IllegalStateException(
                "A project must be created from an approved quotation — open the quotation and use 'Approve & Create Project'.");
    }

    /** Workflow action: moves an approved-and-converted project from PLANNING into execution. */
    public Project startExecution(Long id, User user) {
        Project project = getProjectById(id);
        if (!"PLANNING".equalsIgnoreCase(project.getStatus()) && !"PENDING".equalsIgnoreCase(project.getStatus())
                && !"APPROVED".equalsIgnoreCase(project.getStatus())) {
            throw new IllegalStateException("Execution can only be started from PLANNING/PENDING/APPROVED. Current status: "
                    + project.getStatus());
        }
        project.setStatus("RUNNING");
        if (project.getStartDate() == null) {
            project.setStartDate(java.time.LocalDate.now());
        }
        Project saved = projectRepository.save(project);

        ProjectActivityLog log = new ProjectActivityLog();
        log.setProject(saved);
        log.setUser(user);
        log.setRole("System");
        log.setDescription("Execution started");
        activityLogRepository.save(log);
        return saved;
    }

    public Project updateProject(Long id, Project projectDetails) {
        Project project = getProjectById(id);
        
        project.setProjectName(projectDetails.getProjectName());
        project.setCustomer(projectDetails.getCustomer());
        project.setLead(projectDetails.getLead());
        project.setSiteVisit(projectDetails.getSiteVisit());
        project.setMeasurement(projectDetails.getMeasurement());
        project.setProjectType(projectDetails.getProjectType());
        project.setPriority(projectDetails.getPriority());
        project.setProjectCategory(projectDetails.getProjectCategory());
        project.setPropertyAddress(projectDetails.getPropertyAddress());
        project.setEstimatedCost(projectDetails.getEstimatedCost());
        project.setStartDate(projectDetails.getStartDate());
        project.setEndDate(projectDetails.getEndDate());
        project.setActualCompletionDate(projectDetails.getActualCompletionDate());
        project.setWarrantyEndDate(projectDetails.getWarrantyEndDate());
        // COMPLETED is set only by the Complete / Handover actions — an edit can't switch it on or off.
        String nextStatus = projectDetails.getStatus();
        boolean wasCompleted = "COMPLETED".equalsIgnoreCase(project.getStatus());
        if (nextStatus != null && wasCompleted == "COMPLETED".equalsIgnoreCase(nextStatus)) {
            project.setStatus(nextStatus);
        }
        // progress is auto-derived from the phase rollup — ignore any value in the payload.
        project.setBudget(projectDetails.getBudget());
        project.setSpentAmount(projectDetails.getSpentAmount());
        project.setProjectDescription(projectDetails.getProjectDescription());
        project.setInternalNotes(projectDetails.getInternalNotes());
        project.setCustomerNotes(projectDetails.getCustomerNotes());
        project.setProjectNotes(projectDetails.getProjectNotes());
        
        return projectRepository.save(project);
    }

    /**
     * Assign the project's two-person leadership pair. The top-suitability pick becomes the
     * Project Manager and the second becomes the Assistant Manager. Either id may be null to clear
     * that slot. This is the "Assign Team" action — it sets project roles, not task assignments.
     */
    @Transactional
    public Project assignTeam(Long id, Long projectManagerId, Long assistantManagerId) {
        Project project = getProjectById(id);
        project.setProjectManager(projectManagerId == null ? null
                : userRepository.findById(projectManagerId).orElseThrow(
                        () -> new RuntimeException("User not found: " + projectManagerId)));
        project.setAssistantManager(assistantManagerId == null ? null
                : userRepository.findById(assistantManagerId).orElseThrow(
                        () -> new RuntimeException("User not found: " + assistantManagerId)));
        Project saved = projectRepository.save(project);
        // The team runs the project's shared Execution & Installation task — put them on it so it
        // shows in their employee portal.
        Long projectId = saved.getId();
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() {
                            employeeTaskService.assignProjectTeamToExecution(projectId);
                        }
                    });
        } else {
            employeeTaskService.assignProjectTeamToExecution(projectId);
        }
        return saved;
    }

    public void deleteProject(Long id, String reason, User user) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Please give a remark for deleting this project.");
        Project project = getProjectById(id);
        if (!customerPaymentRepository.findByProjectIdAndIsDeletedFalseOrderByPaymentDateDesc(id).isEmpty()) {
            throw new IllegalStateException("This project has recorded payments. Delete those payments first, then delete the project.");
        }
        boolean liveInvoice = invoiceRepository.findByProjectId(id).stream()
                .anyMatch(i -> !Boolean.TRUE.equals(i.getIsDeleted()) && !"CANCELLED".equalsIgnoreCase(i.getStatus()));
        if (liveInvoice) {
            throw new IllegalStateException("This project has invoices. Cancel them first, then delete the project.");
        }
        project.setDeleteReason(reason.trim());
        project.setIsDeleted(true);
        project.setDeletedAt(java.time.LocalDateTime.now());
        project.setDeletedBy(user != null ? user.getEmail() : "system");
        projectRepository.save(project);
    }
    
    private static final java.util.Set<String> MOVE_TO_STATUSES = java.util.Set.of("PLANNING", "RUNNING", "ON_HOLD", "PAUSED", "COMPLETED");

    /** Moves a project to another status — including back from Completed / Cancelled — with a required remark. */
    @Transactional
    public Project changeStatus(Long id, String status, String remarks, User user) {
        String target = status == null ? "" : status.trim().toUpperCase();
        if (!MOVE_TO_STATUSES.contains(target)) throw new IllegalArgumentException("Can't move a project to " + target + ".");
        if (remarks == null || remarks.isBlank()) throw new IllegalArgumentException("Please give a remark for changing the status.");
        Project project = getProjectById(id);
        String old = project.getStatus() == null ? "" : project.getStatus().toUpperCase();
        if (old.equals(target)) return project;
        if ("CANCELLED".equals(old)) {
            project.setCancelledAt(null);
            project.setCancelledBy(null);
            project.setCancellationReason(null);
        }
        // Leaving Completed keeps the first completion date: warranty and the completion incentive were
        // based on it, and completing again after a rework must not move or repeat them.
        boolean completedBefore = project.getActualCompletionDate() != null;
        if ("COMPLETED".equals(target) && project.getActualCompletionDate() == null) {
            project.setActualCompletionDate(java.time.LocalDate.now());
        }
        project.setStatus(target);
        Project saved = projectRepository.save(project);
        ProjectActivityLog log = new ProjectActivityLog();
        log.setProject(saved);
        log.setUser(user);
        log.setRole("Admin");
        log.setDescription("Status changed " + old + " → " + target + ". Remark: " + remarks.trim());
        activityLogRepository.save(log);
        if ("COMPLETED".equals(target) && !completedBefore) payrollService.notifyProjectIncentive(saved);
        return saved;
    }

    public ProjectStage addStage(Long projectId, ProjectStage stage) {
        Project project = getProjectById(projectId);
        stage.setProject(project);
        return stageRepository.save(stage);
    }
    
    public ProjectDailyLog addDailyLog(Long projectId, ProjectDailyLog log, User user) {
        Project project = getProjectById(projectId);
        log.setProject(project);
        log.setReportedBy(user);
        return dailyLogRepository.save(log);
    }
    
    public ProjectQualityCheck addQualityCheck(Long projectId, ProjectQualityCheck check, User user) {
        Project project = getProjectById(projectId);
        check.setProject(project);
        check.setInspector(user);
        ProjectQualityCheck saved = qualityCheckRepository.save(check);

        // A failed inspection spawns corrective rework (spec §39). The completion gate already blocks
        // project completion while any REJECTED/REWORK_REQUIRED check is unresolved, and the new task
        // is a plain open task anyone eligible can pick up and, after fixing, re-inspect.
        if ("REJECTED".equals(saved.getStatus()) || "REWORK_REQUIRED".equals(saved.getStatus())) {
            String what = saved.getItemChecked() != null ? saved.getItemChecked()
                    : saved.getChecklistCategory() != null ? saved.getChecklistCategory() : "work";
            Task rework = new Task();
            rework.setProject(project);
            rework.setTaskName("Rework: " + what);
            rework.setDescription("Quality inspection failed (" + saved.getStatus() + ")"
                    + (saved.getRemarks() != null ? ": " + saved.getRemarks() : "") + ". Correct and re-inspect.");
            rework.setPriority("HIGH");
            rework.setStatus("PENDING");
            rework.setSource("MANUAL");
            Task savedRework = taskRepository.save(rework);
            taskChecklistService.ensureDefaultChecklist(savedRework);
            if (project.getProjectManager() != null) {
                notificationService.dispatch("Rework raised",
                        "Quality check failed on " + project.getProjectName() + " — rework task created.",
                        "TASK", project.getProjectManager().getId(), "/projects/" + project.getId());
            }
        }
        return saved;
    }

    public ProjectCustomerApproval addCustomerApproval(Long projectId, ProjectCustomerApproval approval) {
        Project project = getProjectById(projectId);
        approval.setProject(project);
        return approvalRepository.save(approval);
    }
    
    public ProjectActivityLog addActivityLog(Long projectId, ProjectActivityLog log, User user) {
        Project project = getProjectById(projectId);
        log.setProject(project);
        log.setUser(user);
        return activityLogRepository.save(log);
    }
    
    public ProjectIssue addIssue(Long projectId, ProjectIssue issue) {
        Project project = getProjectById(projectId);
        issue.setProject(project);
        return issueRepository.save(issue);
    }
    
    public ProjectRisk addRisk(Long projectId, ProjectRisk risk) {
        Project project = getProjectById(projectId);
        risk.setProject(project);
        return riskRepository.save(risk);
    }
    
    public ProjectDocument addDocument(Long projectId, ProjectDocument document, User user) {
        Project project = getProjectById(projectId);
        document.setProject(project);
        document.setUploadedBy(user);
        ProjectDocument saved = documentRepository.save(document);
        timelineService.projectDocumentAdded(saved.getId(), projectId, saved.getFileName(), saved.getDocumentType(),
                saved.getRemarks(), user);
        return saved;
    }

    /** Point an existing document row at a new (e.g. edited) file, keeping its type/remarks/history. */
    public ProjectDocument replaceDocumentFile(Long docId, String fileUrl, String fileName) {
        ProjectDocument doc = documentRepository.findById(docId)
                .orElseThrow(() -> new RuntimeException("Document not found"));
        if (fileUrl != null && !fileUrl.isBlank()) doc.setFileUrl(fileUrl);
        if (fileName != null && !fileName.isBlank()) {
            doc.setFileName(fileName.length() > 200 ? fileName.substring(0, 200) : fileName);
        }
        return documentRepository.save(doc);
    }

    /** Rename / re-type / describe a directly uploaded project document. */
    public ProjectDocument updateDocumentDetails(Long docId, String fileName, String documentType, String remarks) {
        ProjectDocument doc = documentRepository.findById(docId)
                .orElseThrow(() -> new RuntimeException("Document not found"));
        if (fileName != null && !fileName.isBlank()) {
            doc.setFileName(fileName.length() > 200 ? fileName.substring(0, 200) : fileName.trim());
        }
        if (documentType != null && !documentType.isBlank()) doc.setDocumentType(documentType.trim());
        if (remarks != null) doc.setRemarks(remarks.isBlank() ? null : remarks.trim());
        return documentRepository.save(doc);
    }

    /** Remove a directly uploaded project document (soft delete; files from other modules aren't touched). */
    public void deleteDocument(Long docId) {
        ProjectDocument doc = documentRepository.findById(docId)
                .orElseThrow(() -> new RuntimeException("Document not found"));
        doc.setIsDeleted(true);
        doc.setDeletedAt(java.time.LocalDateTime.now());
        documentRepository.save(doc);
        if (doc.getProject() != null) timelineService.projectDocumentDeleted(doc.getId(), doc.getProject().getId(), doc.getFileName());
    }

    public ProjectPayment addPayment(Long projectId, ProjectPayment payment, User user) {
        Project project = getProjectById(projectId);
        payment.setProject(project);
        payment.setReceivedBy(user);
        return paymentRepository.save(payment);
    }
    
    /** Back-compat entry point — enforces the completion gate (no override). */
    public Project completeProject(Long projectId, String certificateBase64) {
        return completeProject(projectId, certificateBase64, false);
    }

    /**
     * Complete a project, gated on {@link ProjectCompletionService}. Completion is refused while any
     * required condition is unmet unless {@code force} is set (an admin override for exceptions).
     */
    public Project completeProject(Long projectId, String certificateBase64, boolean force) {
        Project project = getProjectById(projectId);
        if (!force) {
            String blocking = projectCompletionService.blockingSummary(projectId);
            if (!blocking.isEmpty()) {
                throw new IllegalStateException("Project isn't ready to complete — " + blocking
                        + ". Resolve these or override to force completion.");
            }
        }
        boolean completedBefore = project.getActualCompletionDate() != null;
        project.setStatus("COMPLETED");
        project.setProgress(100);
        if (!completedBefore) project.setActualCompletionDate(java.time.LocalDate.now());
        project.setCompletionCertificateBase64(certificateBase64);
        closeOpenProjectTasks(projectId);
        Project done = projectRepository.save(project);
        if (!completedBefore) payrollService.notifyProjectIncentive(done);
        return done;
    }

    /**
     * "Mark Completed" from the project header: the team confirms the client approved the work and
     * every product was delivered, attaches handover photos, and the project is completed and
     * handed over in one step. Photos are saved to the project's documents ("Handover Photos").
     * Still gated on {@link ProjectCompletionService} unless {@code force} is set.
     */
    @org.springframework.transaction.annotation.Transactional
    public Project completeWithHandover(Long projectId, boolean clientApproved, boolean productsDelivered,
                                        String notes, List<String> photoUrls, boolean force, User user) {
        if (!clientApproved) throw new IllegalArgumentException("Confirm the client has approved the work.");
        if (!productsDelivered) throw new IllegalArgumentException("Confirm all products have been delivered.");
        Project project = getProjectById(projectId);
        if ("COMPLETED".equalsIgnoreCase(project.getStatus())) {
            throw new IllegalStateException("Project is already completed.");
        }
        if (!force) {
            String blocking = projectCompletionService.blockingSummary(projectId);
            if (!blocking.isEmpty()) {
                throw new IllegalStateException("Project isn't ready to complete — " + blocking
                        + ". Resolve these or override to force completion.");
            }
        }
        java.time.LocalDate today = java.time.LocalDate.now();
        // A reworked project (reopened after handover) keeps its first completion date — warranty and the
        // completion incentive stay with the original handover; only the handover date moves.
        boolean rework = project.getActualCompletionDate() != null || project.getHandoverDate() != null;
        project.setStatus("COMPLETED");
        project.setProgress(100);
        if (project.getActualCompletionDate() == null) project.setActualCompletionDate(today);
        project.setHandoverDate(today);
        String trimmed = notes == null ? "" : notes.trim();
        String summary = "Client approved · All products delivered" + (trimmed.isEmpty() ? "" : " — " + trimmed);
        project.setHandoverNotes(summary.length() > 500 ? summary.substring(0, 500) : summary);
        closeOpenProjectTasks(projectId);
        Project saved = projectRepository.save(project);
        if (!rework) payrollService.notifyProjectIncentive(saved);

        int photos = 0;
        if (photoUrls != null) {
            for (String url : photoUrls) {
                if (url == null || url.isBlank()) continue;
                ProjectDocument doc = new ProjectDocument();
                doc.setProject(saved);
                doc.setDocumentType("Handover Photos");
                doc.setFileUrl(url);
                doc.setFileName("Handover photo " + (++photos));
                doc.setUploadedBy(user);
                doc.setRemarks("Taken at handover on " + today);
                documentRepository.save(doc);
            }
        }

        ProjectActivityLog log = new ProjectActivityLog();
        log.setProject(saved);
        log.setUser(user);
        log.setRole("System");
        log.setDescription((rework ? "Additional work completed & handed over again" : "Project completed & handed over")
                + " — client approved, all products delivered"
                + (photos > 0 ? ", " + photos + " handover photo" + (photos == 1 ? "" : "s") : "")
                + (force ? " (readiness checklist overridden)" : ""));
        activityLogRepository.save(log);
        return saved;
    }

    // =====================================================================
    // Customer handover flow — stage tasks + progress bar + handover
    // =====================================================================

    /** Recommended (not fixed) stages; Installation is auto-seeded and required. */
    private static final List<String> HANDOVER_STAGES =
            List.of("Stitching", "Shipping", "Manufacturing", "Installation", "Fitting");

    private int stageOrder(String stage) {
        int i = HANDOVER_STAGES.indexOf(stage);
        return i < 0 ? HANDOVER_STAGES.size() : i;
    }

    /**
     * Ensure the project has its required "Installation" handover stage. Projects run through the
     * workflow already own an "Execution & Installation" task (or, on older projects, a separate
     * Installation template task) — that task IS the Installation stage, so it is tagged rather than a
     * second task being created. A blank stand-alone "Installation" task seeded before that link existed
     * is retired. Only projects with neither get a plain Installation task.
     */
    private void ensureInstallationTask(Project project) {
        Long pid = project.getId();
        Task owner = projectWorkService.findInstallationTask(pid);
        if (owner == null) owner = projectWorkService.findExecutionTask(pid);
        if (owner != null) {
            if (!"Installation".equalsIgnoreCase(owner.getStage())) {
                owner.setStage("Installation");
                taskRepository.save(owner);
            }
            Long ownerId = owner.getId();
            for (Task dup : taskRepository.findByProjectId(pid)) {
                boolean blankSeed = !dup.getId().equals(ownerId)
                        && !Boolean.TRUE.equals(dup.getIsDeleted())
                        && dup.getTaskTemplate() == null
                        && "Installation".equalsIgnoreCase(dup.getStage())
                        && "Installation".equalsIgnoreCase(dup.getTaskName())
                        && "PENDING".equalsIgnoreCase(dup.getStatus())
                        && (dup.getProgress() == null || dup.getProgress() == 0);
                if (blankSeed) {
                    dup.setStatus("CANCELLED");
                    dup.setIsDeleted(true);
                    taskRepository.save(dup);
                }
            }
            return;
        }
        boolean has = taskRepository.findByProjectId(pid).stream()
                .anyMatch(t -> "Installation".equalsIgnoreCase(t.getStage()) && !Boolean.TRUE.equals(t.getIsDeleted()));
        if (has) return;
        Task t = new Task();
        t.setTaskName("Installation");
        t.setStage("Installation");
        t.setProject(project);
        t.setStatus("PENDING");
        t.setPriority("MEDIUM");
        t.setProgress(0);
        t.setSource("MANUAL");
        taskRepository.save(t);
    }

    /** Handover board: the project's stage tasks, the rolled-up % and whether handover can happen. */
    @Transactional
    public Map<String, Object> getHandover(Long projectId) {
        Project project = getProjectById(projectId);
        ensureInstallationTask(project);
        List<Task> tasks = taskRepository.findByProjectId(projectId).stream()
                .filter(t -> t.getStage() != null && !Boolean.TRUE.equals(t.getIsDeleted()))
                .sorted(java.util.Comparator
                        .comparingInt((Task t) -> stageOrder(t.getStage()))
                        .thenComparing(t -> t.getId() == null ? 0L : t.getId()))
                .toList();

        // The Execution & Installation task's % is computed from the Execution board, not set by hand.
        boolean tracked = projectWorkService.hasWorkLines(projectId);
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        int sum = 0;
        for (Task t : tasks) {
            int p = t.getProgress() == null ? 0 : t.getProgress();
            sum += p;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.getId());
            m.put("taskName", t.getTaskName());
            m.put("stage", t.getStage());
            m.put("progress", p);
            m.put("status", t.getStatus());
            m.put("dueDate", t.getDueDate());
            m.put("required", "Installation".equalsIgnoreCase(t.getStage()));
            m.put("autoProgress", tracked && (ProjectWorkService.isExecutionTask(t) || ProjectWorkService.isInstallationTask(t)));
            rows.add(m);
        }
        int pct = tasks.isEmpty() ? 0 : Math.round((float) sum / tasks.size());
        boolean allComplete = !tasks.isEmpty()
                && tasks.stream().allMatch(t -> (t.getProgress() == null ? 0 : t.getProgress()) >= 100);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("projectId", projectId);
        result.put("projectStatus", project.getStatus());
        result.put("tasks", rows);
        result.put("taskCount", tasks.size());
        result.put("progressPercent", pct);
        result.put("allComplete", allComplete);
        result.put("canHandover", allComplete && !"COMPLETED".equalsIgnoreCase(project.getStatus()));
        result.put("handoverDate", project.getHandoverDate());
        result.put("handoverNotes", project.getHandoverNotes());
        result.put("stages", HANDOVER_STAGES);
        return result;
    }

    /** Hand the project over to the customer once every stage task is 100% — marks it COMPLETED. */
    @Transactional
    public Project handoverProject(Long projectId, String notes) {
        Project project = getProjectById(projectId);
        ensureInstallationTask(project);
        List<Task> tasks = taskRepository.findByProjectId(projectId).stream()
                .filter(t -> t.getStage() != null && !Boolean.TRUE.equals(t.getIsDeleted()))
                .toList();
        boolean allComplete = !tasks.isEmpty()
                && tasks.stream().allMatch(t -> (t.getProgress() == null ? 0 : t.getProgress()) >= 100);
        if (!allComplete) {
            throw new IllegalStateException("All handover tasks must reach 100% before handover.");
        }
        project.setHandoverDate(java.time.LocalDate.now());
        if (notes != null && !notes.isBlank()) project.setHandoverNotes(notes);
        project.setStatus("COMPLETED");
        project.setProgress(100);
        if (project.getActualCompletionDate() == null) project.setActualCompletionDate(java.time.LocalDate.now());
        closeOpenProjectTasks(projectId);
        Project done = projectRepository.save(project);
        payrollService.notifyProjectIncentive(done);
        return done;
    }

    /**
     * Project completed / handed over → every still-open task on the project AND on the lead it came from
     * moves to COMPLETED (rule: completed project = completed work everywhere), so it leaves the
     * employees' To-Do. Service & warranty requests are post-completion work and stay.
     */
    private void closeOpenProjectTasks(Long projectId) {
        Project project = projectRepository.findById(projectId).orElse(null);
        Long leadId = project != null && project.getLead() != null ? project.getLead().getId() : null;
        taskLifecycle.completeAllForProject(projectId, leadId);
    }

    /** Readiness report for the completion gate (drives the UI checklist). */
    public Map<String, Object> getCompletionReadiness(Long projectId) {
        getProjectById(projectId);
        return projectCompletionService.evaluate(projectId);
    }

    /** Site visit summary for the Project detail page: totals, latest/upcoming visit and assigned employees. */
    public Map<String, Object> getSiteVisitsSummary(Long projectId) {
        getProjectById(projectId);
        List<SiteVisit> visits = siteVisitRepository.findByProjectIdAndIsDeletedFalseOrderByScheduledDateDesc(projectId);
        java.time.LocalDate today = java.time.LocalDate.now();

        Map<String, Object> summary = new java.util.LinkedHashMap<>();
        summary.put("totalVisits", visits.size());
        summary.put("latestVisit", visits.stream()
                .filter(v -> v.getScheduledDate() != null && !v.getScheduledDate().isAfter(today))
                .findFirst().map(com.arudra.crm.dto.sitevisit.SiteVisitListItemDTO::from).orElse(null));
        summary.put("upcomingVisit", visits.stream()
                .filter(v -> v.getScheduledDate() != null && v.getScheduledDate().isAfter(today))
                .min(java.util.Comparator.comparing(SiteVisit::getScheduledDate))
                .map(com.arudra.crm.dto.sitevisit.SiteVisitListItemDTO::from).orElse(null));

        java.util.Map<Long, String> employeeNames = new java.util.LinkedHashMap<>();
        for (SiteVisit v : visits) {
            for (SiteVisitAssignment a : siteVisitAssignmentRepository.findBySiteVisitId(v.getId())) {
                if (a.getAssignedUser() != null) {
                    employeeNames.put(a.getAssignedUser().getId(), a.getAssignedUser().getName());
                }
            }
        }
        summary.put("assignedEmployees", employeeNames.values());
        summary.put("recentVisits", visits.stream().limit(5)
                .map(com.arudra.crm.dto.sitevisit.SiteVisitListItemDTO::from).toList());
        return summary;
    }

    // =====================================================================
    // Phases
    // =====================================================================

    public List<ProjectPhase> getPhases(Long projectId) {
        return phaseRepository.findByProjectIdOrderBySequenceAsc(projectId);
    }

    public ProjectPhase getPhaseById(Long phaseId) {
        return phaseRepository.findById(phaseId).orElseThrow(() -> new RuntimeException("Project phase not found"));
    }

    public ProjectPhase addPhase(Long projectId, ProjectPhase phase) {
        phase.setProject(getProjectById(projectId));
        return phaseRepository.save(phase);
    }

    public ProjectPhase updatePhase(Long phaseId, ProjectPhase details) {
        ProjectPhase phase = getPhaseById(phaseId);
        phase.setName(details.getName());
        phase.setSequence(details.getSequence());
        phase.setStatus(details.getStatus());
        phase.setBudget(details.getBudget());
        phase.setEstimatedCost(details.getEstimatedCost());
        phase.setActualCost(details.getActualCost());
        phase.setStartDate(details.getStartDate());
        phase.setEndDate(details.getEndDate());
        phase.setRemarks(details.getRemarks());
        // completionPercentage is auto-maintained by the rollup — never set from the payload.
        // status stays settable here so a manager can flag ON_HOLD; the rollup respects ON_HOLD.
        return phaseRepository.save(phase);
    }

    public void deletePhase(Long phaseId) {
        phaseRepository.delete(getPhaseById(phaseId));
    }

    // =====================================================================
    // Rooms
    // =====================================================================

    public List<ProjectRoom> getRooms(Long phaseId) {
        return roomRepository.findByPhaseIdOrderByIdAsc(phaseId);
    }

    public ProjectRoom getRoomById(Long roomId) {
        return roomRepository.findById(roomId).orElseThrow(() -> new RuntimeException("Project room not found"));
    }

    public ProjectRoom addRoom(Long phaseId, ProjectRoom room) {
        room.setPhase(getPhaseById(phaseId));
        return roomRepository.save(room);
    }

    public ProjectRoom updateRoom(Long roomId, ProjectRoom details) {
        ProjectRoom room = getRoomById(roomId);
        room.setRoomName(details.getRoomName());
        room.setFloorName(details.getFloorName());
        room.setRoomType(details.getRoomType());
        room.setRemarks(details.getRemarks());
        // completionPercentage / status are auto-maintained by the rollup — never set from the payload.
        return roomRepository.save(room);
    }

    public void deleteRoom(Long roomId) {
        roomRepository.delete(getRoomById(roomId));
    }

    // =====================================================================
    // Room items
    // =====================================================================

    public List<ProjectRoomItem> getItems(Long roomId) {
        List<ProjectRoomItem> items = roomItemRepository.findByRoomIdOrderByIdAsc(roomId);
        items.forEach(this::resolveAssignedResource);
        return items;
    }

    /**
     * Every work item of a project as a compact, cycle-safe projection — the source for the
     * "Update Work" batch sheet (pick many items across rooms, apply progress once).
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getAllItemsForProject(Long projectId) {
        List<Map<String, Object>> out = new java.util.ArrayList<>();
        for (ProjectRoomItem it : roomItemRepository.findByRoomPhaseProjectId(projectId)) {
            ProjectRoom room = it.getRoom();
            ProjectPhase phase = room != null ? room.getPhase() : null;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", it.getId());
            m.put("itemName", it.getItemName());
            m.put("itemType", it.getItemType());
            m.put("progress", it.getProgress() == null ? 0 : it.getProgress());
            m.put("status", it.getStatus());
            m.put("locked", Boolean.TRUE.equals(it.getLocked()));
            m.put("delayed", it.isDelayed());
            m.put("roomId", room != null ? room.getId() : null);
            m.put("roomName", room != null ? room.getRoomName() : null);
            m.put("floorName", room != null ? room.getFloorName() : null);
            m.put("phaseId", phase != null ? phase.getId() : null);
            m.put("phaseName", phase != null ? phase.getName() : null);
            out.add(m);
        }
        return out;
    }

    public ProjectRoomItem getItemById(Long itemId) {
        return roomItemRepository.findById(itemId).orElseThrow(() -> new RuntimeException("Project room item not found"));
    }

    @Transactional
    public ProjectRoomItem addItem(Long roomId, ProjectRoomItem item) {
        item.setRoom(getRoomById(roomId));
        normalizeItemLifecycle(item, null, null);
        ProjectRoomItem saved = roomItemRepository.save(item);
        logItemEvent(saved, null, "CREATED", 0, saved.getProgress(), null, saved.getStatus(),
                "Work item added", saved.getPhotos());
        recalcRoom(saved.getRoom());
        notifyItem(saved, "Task Added", saved.getItemName() + " added to " + roomName(saved));
        if (itemAssigned(saved)) {
            notifyItem(saved, "Task Assigned", saved.getItemName() + " assigned in " + roomName(saved));
        }
        resolveAssignedResource(saved);
        return saved;
    }

    /** True once this work item has a workforce resource attached. */
    private boolean itemAssigned(ProjectRoomItem item) {
        return item.getResourceType() != null && item.getResourceId() != null;
    }

    /** Populate the transient resolved-resource view for display (name/type/contact). */
    private void resolveAssignedResource(ProjectRoomItem item) {
        if (item != null && itemAssigned(item)) {
            item.setAssignedResource(workforceResourceService.resolve(item.getResourceType(), item.getResourceId()));
        }
    }

    /**
     * Full metadata + progress edit. Progress/status changes route through the same rollup and
     * timeline logging as the dedicated progress endpoint. A completed (locked) item cannot be
     * edited here — it must be reopened first by a Manager/Admin.
     */
    @Transactional
    public ProjectRoomItem updateItem(Long itemId, ProjectRoomItem details, User user) {
        ProjectRoomItem item = getItemById(itemId);
        int oldProgress = item.getProgress() == null ? 0 : item.getProgress();
        String oldStatus = item.getStatus();
        boolean wasAssigned = itemAssigned(item);

        if (Boolean.TRUE.equals(item.getLocked())) {
            throw new RuntimeException("This work item is completed and locked. A Manager/Admin must reopen it before editing.");
        }

        item.setItemType(details.getItemType());
        item.setItemName(details.getItemName());
        item.setDescription(details.getDescription());
        item.setQuantity(details.getQuantity());
        item.setUnit(details.getUnit());
        item.setRemarks(details.getRemarks());
        item.setPlannedStartDate(details.getPlannedStartDate());
        item.setPlannedEndDate(details.getPlannedEndDate());
        item.setActualStartDate(details.getActualStartDate());
        // Unified workforce assignment (validated); null clears the assignment.
        String newType = com.arudra.crm.entity.ResourceType.normalize(details.getResourceType());
        if (newType != null && details.getResourceId() != null) {
            if (!workforceResourceService.exists(newType, details.getResourceId())) {
                throw new RuntimeException("Unknown workforce resource: " + newType + " #" + details.getResourceId());
            }
            item.setResourceType(newType);
            item.setResourceId(details.getResourceId());
        } else {
            item.setResourceType(null);
            item.setResourceId(null);
        }
        if (details.getPhotos() != null) item.setPhotos(details.getPhotos());
        if (details.getProgress() != null) item.setProgress(details.getProgress());
        if (details.getStatus() != null) item.setStatus(details.getStatus());

        return applyItemChange(item, user, oldProgress, oldStatus, wasAssigned, details.getRemarks());
    }

    /** Lightweight progress update used by the work-item card (progress slider + status + note + photos). */
    @Transactional
    public ProjectRoomItem updateItemProgress(Long itemId, Integer progress, String status,
                                              String remarks, String photos, User user) {
        ProjectRoomItem item = getItemById(itemId);
        int oldProgress = item.getProgress() == null ? 0 : item.getProgress();
        String oldStatus = item.getStatus();

        if (Boolean.TRUE.equals(item.getLocked())) {
            throw new RuntimeException("This work item is completed and locked. A Manager/Admin must reopen it before updating progress.");
        }

        if (progress != null) item.setProgress(progress);
        if (status != null && !status.isBlank()) item.setStatus(status);
        if (photos != null) item.setPhotos(photos);
        if (remarks != null && !remarks.isBlank()) item.setRemarks(remarks);

        boolean wasAssigned = itemAssigned(item);
        return applyItemChange(item, user, oldProgress, oldStatus, wasAssigned, remarks);
    }

    /**
     * Record a whole day's work in one shot: apply the same progress/status to several work items
     * (across any rooms/phases) so the crew never has to open each one. Locked/complete or missing
     * items are skipped, not errored, and each surviving change runs the normal rollup + audit log —
     * so the project bar moves once for the batch.
     */
    @Transactional
    public Map<String, Object> bulkUpdateItemProgress(List<Long> itemIds, Integer progress, String status,
                                                      String remarks, String photos, User user) {
        int updated = 0, skipped = 0;
        if (itemIds != null) {
            for (Long id : itemIds) {
                if (id == null) { skipped++; continue; }
                ProjectRoomItem item = roomItemRepository.findById(id).orElse(null);
                if (item == null || Boolean.TRUE.equals(item.getLocked())) { skipped++; continue; }
                updateItemProgress(id, progress, status, remarks, photos, user);
                updated++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("updated", updated);
        result.put("skipped", skipped);
        return result;
    }

    /** Manager/Admin reopen of a completed item: clears the lock and drops it back to IN_PROGRESS. */
    @Transactional
    public ProjectRoomItem reopenItem(Long itemId, User user) {
        ProjectRoomItem item = getItemById(itemId);
        int oldProgress = item.getProgress() == null ? 0 : item.getProgress();
        String oldStatus = item.getStatus();
        item.setLocked(false);
        item.setCompletedDate(null);
        if (item.getProgress() != null && item.getProgress() >= 100) item.setProgress(99);
        item.setStatus("IN_PROGRESS");
        ProjectRoomItem saved = roomItemRepository.save(item);
        logItemEvent(saved, user, "REOPENED", oldProgress, saved.getProgress(), oldStatus, saved.getStatus(),
                "Work item reopened", null);
        recalcRoom(saved.getRoom());
        notifyItem(saved, "Task Reopened", saved.getItemName() + " was reopened in " + roomName(saved));
        return saved;
    }

    @Transactional
    public void deleteItem(Long itemId) {
        ProjectRoomItem item = getItemById(itemId);
        ProjectRoom room = item.getRoom();
        itemProgressLogRepository.deleteAll(itemProgressLogRepository.findByItemIdOrderByLogTimeAsc(itemId));
        roomItemRepository.delete(item);
        recalcRoom(room); // deleting a work item changes the room average
    }

    /**
     * Applies completion rules, appends a timeline/audit row when progress or status changed,
     * fires notifications, and rolls the change up to room/phase/project. Shared by every item mutation.
     */
    private ProjectRoomItem applyItemChange(ProjectRoomItem item, User user, int oldProgress,
                                            String oldStatus, boolean wasAssigned, String remarks) {
        normalizeItemLifecycle(item, oldProgress, oldStatus);
        ProjectRoomItem saved = roomItemRepository.save(item);

        int newProgress = saved.getProgress() == null ? 0 : saved.getProgress();
        String newStatus = saved.getStatus();
        boolean progressChanged = newProgress != oldProgress;
        boolean statusChanged = !java.util.Objects.equals(oldStatus, newStatus);

        if (progressChanged || statusChanged) {
            String event = "COMPLETED".equalsIgnoreCase(newStatus) ? "COMPLETED"
                    : progressChanged ? "PROGRESS_UPDATED" : "STATUS_CHANGED";
            logItemEvent(saved, user, event, oldProgress, newProgress, oldStatus, newStatus, remarks, saved.getPhotos());
        }

        // Notifications for the meaningful transitions.
        boolean nowAssigned = itemAssigned(saved);
        if (nowAssigned && !wasAssigned) {
            notifyItem(saved, "Task Assigned", saved.getItemName() + " assigned in " + roomName(saved));
        }
        if (statusChanged) {
            if ("STARTED".equalsIgnoreCase(newStatus) || "IN_PROGRESS".equalsIgnoreCase(newStatus)) {
                notifyItem(saved, "Task Started", saved.getItemName() + " started in " + roomName(saved));
            } else if ("INSPECTION".equalsIgnoreCase(newStatus)) {
                notifyItem(saved, "Inspection Required", saved.getItemName() + " is awaiting inspection in " + roomName(saved));
            } else if ("COMPLETED".equalsIgnoreCase(newStatus)) {
                notifyItem(saved, "Task Completed", saved.getItemName() + " completed in " + roomName(saved));
                // Office finished the work item → its generated task closes for every assignee.
                if (saved.getBoqItemId() != null) {
                    taskRepository.findByGeneratedFromBoqItemId(saved.getBoqItemId())
                            .filter(t -> !"COMPLETED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus()))
                            .ifPresent(taskLifecycle::close);
                }
            }
        } else if (progressChanged) {
            notifyItem(saved, "Progress Updated", saved.getItemName() + " is now " + newProgress + "% in " + roomName(saved));
        }

        recalcRoom(saved.getRoom());
        resolveAssignedResource(saved);
        return saved;
    }

    /**
     * Enforces the item-level completion rules before save:
     * progress>=100 -> COMPLETED + completedDate + lock; progress moving above 0 auto-starts;
     * a still-PENDING item with an assignee becomes ASSIGNED.
     */
    private void normalizeItemLifecycle(ProjectRoomItem item, Integer oldProgress, String oldStatus) {
        Integer p = item.getProgress();
        if (p == null) { p = 0; item.setProgress(0); }
        if (p < 0) { p = 0; item.setProgress(0); }
        if (p > 100) { p = 100; item.setProgress(100); }

        if (p >= 100) {
            item.setStatus("COMPLETED");
            item.setProgress(100);
            if (item.getCompletedDate() == null) item.setCompletedDate(java.time.LocalDate.now());
            item.setLocked(true);
            if (item.getActualStartDate() == null) item.setActualStartDate(java.time.LocalDate.now());
            return;
        }

        // Below 100 -> never keep a stale COMPLETED/locked state.
        item.setLocked(false);
        if ("COMPLETED".equalsIgnoreCase(item.getStatus())) {
            item.setStatus(p > 0 ? "IN_PROGRESS" : "PENDING");
            item.setCompletedDate(null);
        }

        boolean assigned = itemAssigned(item);
        if (p > 0) {
            if (item.getStatus() == null || "PENDING".equalsIgnoreCase(item.getStatus())
                    || "ASSIGNED".equalsIgnoreCase(item.getStatus()) || "MATERIAL_READY".equalsIgnoreCase(item.getStatus())) {
                item.setStatus("IN_PROGRESS");
            }
            if (item.getActualStartDate() == null) item.setActualStartDate(java.time.LocalDate.now());
        } else { // p == 0
            if (item.getStatus() == null || "PENDING".equalsIgnoreCase(item.getStatus())) {
                item.setStatus(assigned ? "ASSIGNED" : "PENDING");
            }
        }
    }

    private void logItemEvent(ProjectRoomItem item, User user, String eventType, Integer oldProgress,
                              Integer newProgress, String oldStatus, String newStatus, String remarks, String photos) {
        ProjectItemProgressLog log = new ProjectItemProgressLog();
        log.setItem(item);
        log.setUser(user);
        log.setEventType(eventType);
        log.setOldProgress(oldProgress);
        log.setNewProgress(newProgress);
        log.setOldStatus(oldStatus);
        log.setNewStatus(newStatus);
        log.setRemarks(remarks);
        log.setPhotos(photos);
        log.setLogTime(java.time.LocalDateTime.now());
        itemProgressLogRepository.save(log);
    }

    public List<ProjectItemProgressLog> getItemTimeline(Long itemId) {
        getItemById(itemId);
        return itemProgressLogRepository.findByItemIdOrderByLogTimeAsc(itemId);
    }

    private String roomName(ProjectRoomItem item) {
        return item.getRoom() != null ? item.getRoom().getRoomName() : "room";
    }

    private void notifyItem(ProjectRoomItem item, String title, String message) {
        ProjectRoom room = item.getRoom();
        if (room == null || room.getPhase() == null || room.getPhase().getProject() == null) return;
        Project project = room.getPhase().getProject();
        String link = "/projects/" + project.getId();
        java.util.Set<Long> recipients = new java.util.LinkedHashSet<>();
        if (project.getProjectManager() != null) recipients.add(project.getProjectManager().getId());
        if (project.getSiteEngineer() != null) recipients.add(project.getSiteEngineer().getId());
        // Employee assignees get a personal notification; contractors have no login, so the PM/engineer above cover them.
        if (com.arudra.crm.entity.ResourceType.EMPLOYEE.equals(item.getResourceType()) && item.getResourceId() != null) {
            recipients.add(item.getResourceId());
        }
        for (Long uid : recipients) {
            notificationService.dispatch(title, message + " (" + project.getProjectName() + ")", "PROJECT", uid, link);
        }
    }

    // =====================================================================
    // Automatic progress rollup: Item -> Room -> Phase -> Project.
    // Incremental — each mutation recomputes only the affected room, its phase and the project.
    // =====================================================================

    /** Completion close-out for BOQ-tracked projects: every open work item is finished (100%, locked). */
    @Transactional
    public int completeAllRoomItems(Long projectId) {
        java.util.Set<ProjectRoom> rooms = new java.util.LinkedHashSet<>();
        int n = 0;
        for (ProjectRoomItem item : roomItemRepository.findByRoomPhaseProjectId(projectId)) {
            String st = item.getStatus() == null ? "" : item.getStatus().toUpperCase();
            if ("CANCELLED".equals(st) || "COMPLETED".equals(st)) continue;
            Integer old = item.getProgress();
            item.setProgress(100);
            normalizeItemLifecycle(item, old, st);
            roomItemRepository.save(item);
            if (item.getRoom() != null) rooms.add(item.getRoom());
            n++;
        }
        rooms.forEach(this::recalcRoom);
        return n;
    }

    private void recalcRoom(ProjectRoom room) {
        if (room == null) return;
        List<ProjectRoomItem> items = roomItemRepository.findByRoomIdOrderByIdAsc(room.getId());
        // Cancelled items don't count toward the room's completion.
        List<ProjectRoomItem> counted = items.stream()
                .filter(i -> !"CANCELLED".equalsIgnoreCase(i.getStatus())).toList();

        int pct = counted.isEmpty() ? 0 : (int) Math.round(counted.stream()
                .mapToInt(i -> i.getProgress() == null ? 0 : i.getProgress()).average().orElse(0));
        room.setCompletionPercentage(pct);

        boolean allDone = !counted.isEmpty() && counted.stream()
                .allMatch(i -> "COMPLETED".equalsIgnoreCase(i.getStatus()));
        String prevStatus = room.getStatus();
        if (allDone) {
            room.setStatus("COMPLETED");
            room.setCompletionPercentage(100);
            if (room.getCompletedDate() == null) room.setCompletedDate(java.time.LocalDate.now());
        } else if (!"ON_HOLD".equalsIgnoreCase(prevStatus)) {
            room.setStatus(pct > 0 ? "IN_PROGRESS" : "PENDING");
            room.setCompletedDate(null);
        }
        roomRepository.save(room);

        if (allDone && !"COMPLETED".equalsIgnoreCase(prevStatus)) {
            notifyRoomCompleted(room);
        }
        recalcPhase(room.getPhase());
    }

    private void recalcPhase(ProjectPhase phase) {
        if (phase == null) return;
        List<ProjectRoom> rooms = roomRepository.findByPhaseIdOrderByIdAsc(phase.getId());
        int pct = rooms.isEmpty() ? 0 : (int) Math.round(rooms.stream()
                .mapToInt(r -> r.getCompletionPercentage() == null ? 0 : r.getCompletionPercentage())
                .average().orElse(0));
        phase.setCompletionPercentage(pct);

        boolean allDone = !rooms.isEmpty() && rooms.stream()
                .allMatch(r -> "COMPLETED".equalsIgnoreCase(r.getStatus()));
        String prevStatus = phase.getStatus();
        if (allDone) {
            phase.setStatus("COMPLETED");
            phase.setCompletionPercentage(100);
            if (phase.getCompletedDate() == null) phase.setCompletedDate(java.time.LocalDate.now());
        } else if (!"ON_HOLD".equalsIgnoreCase(prevStatus)) {
            phase.setStatus(pct > 0 ? "IN_PROGRESS" : "PLANNING");
            phase.setCompletedDate(null);
        }
        phaseRepository.save(phase);

        if (allDone && !"COMPLETED".equalsIgnoreCase(prevStatus)) {
            notifyProject(phase.getProject(), "Phase Completed",
                    "Phase " + phase.getName() + " is fully completed");
        }
        recalcProject(phase.getProject());
    }

    /** Re-derives the project's work % from its work lines (new projects) or its phases (older ones). */
    @Transactional
    public void refreshProgress(Long projectId) {
        if (projectWorkService.hasWorkLines(projectId)) projectWorkService.recompute(projectId);
        else recalcProject(getProjectById(projectId));
    }

    private void recalcProject(Project project) {
        if (project == null) return;
        List<ProjectPhase> phases = phaseRepository.findByProjectIdOrderBySequenceAsc(project.getId());
        int pct = phases.isEmpty() ? 0 : (int) Math.round(phases.stream()
                .mapToInt(p -> p.getCompletionPercentage() == null ? 0 : p.getCompletionPercentage())
                .average().orElse(0));
        // A completed (signed-off) project stays at 100% even if a phase is reopened later.
        project.setProgress("COMPLETED".equalsIgnoreCase(project.getStatus()) ? 100 : pct);

        // Progress only: a project is completed solely through the Complete / Handover actions
        // (completeProject, completeWithHandover, handover), never by the phase rollup reaching 100%.
        projectRepository.save(project);
        // Let the billing automation react to the new work % (auto-raise due milestone invoices).
        eventPublisher.publishEvent(new com.arudra.crm.event.ProjectProgressChangedEvent(project.getId()));
    }

    private void notifyRoomCompleted(ProjectRoom room) {
        if (room.getPhase() == null) return;
        notifyProject(room.getPhase().getProject(), "Room Completed",
                "Room " + room.getRoomName() + " is fully completed");
    }

    private void notifyProject(Project project, String title, String message) {
        if (project == null) return;
        String link = "/projects/" + project.getId();
        java.util.Set<Long> recipients = new java.util.LinkedHashSet<>();
        if (project.getProjectManager() != null) recipients.add(project.getProjectManager().getId());
        if (project.getSiteEngineer() != null) recipients.add(project.getSiteEngineer().getId());
        for (Long uid : recipients) {
            notificationService.dispatch(title, message + " (" + project.getProjectName() + ")", "PROJECT", uid, link);
        }
    }

    // =====================================================================
    // Material planning
    // =====================================================================

    public List<ProjectMaterialRequirement> getMaterials(Long projectId) {
        return materialRequirementRepository.findByProjectIdOrderByIdAsc(projectId);
    }

    public ProjectMaterialRequirement getMaterialById(Long reqId) {
        return materialRequirementRepository.findById(reqId)
                .orElseThrow(() -> new RuntimeException("Material requirement not found"));
    }

    public ProjectMaterialRequirement addMaterial(Long projectId, ProjectMaterialRequirement requirement) {
        requirement.setProject(getProjectById(projectId));
        ProjectMaterialRequirement saved = materialRequirementRepository.save(requirement);
        checkMaterialShortage(saved);
        return saved;
    }

    public ProjectMaterialRequirement updateMaterial(Long reqId, ProjectMaterialRequirement details) {
        ProjectMaterialRequirement requirement = getMaterialById(reqId);
        requirement.setRequiredQty(details.getRequiredQty());
        requirement.setReservedQty(details.getReservedQty());
        requirement.setIssuedQty(details.getIssuedQty());
        requirement.setReturnedQty(details.getReturnedQty());
        requirement.setConsumedQty(details.getConsumedQty());
        requirement.setUnit(details.getUnit());
        requirement.setRemarks(details.getRemarks());
        ProjectMaterialRequirement saved = materialRequirementRepository.save(requirement);
        checkMaterialShortage(saved);
        return saved;
    }

    private void checkMaterialShortage(ProjectMaterialRequirement requirement) {
        if (requirement.getProduct() == null || requirement.getProject() == null) {
            return;
        }
        if (requirement.getRemainingQty().compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        User pm = requirement.getProject().getProjectManager();
        if (pm == null) {
            return;
        }
        notificationService.dispatch(
                "Material Shortage",
                requirement.getProduct().getName() + " is short by " + requirement.getRemainingQty()
                        + " " + (requirement.getUnit() != null ? requirement.getUnit() : "")
                        + " on " + requirement.getProject().getProjectName(),
                "PROJECT",
                pm.getId(),
                "/projects/" + requirement.getProject().getId());
    }

    public PurchaseOrder requestPurchase(Long reqId, User currentUser) {
        ProjectMaterialRequirement requirement = getMaterialById(reqId);
        BigDecimal remaining = requirement.getRemainingQty();
        if (remaining.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalStateException("No remaining quantity to purchase for this material requirement");
        }
        Product product = requirement.getProduct();
        if (product == null) {
            throw new IllegalStateException("Material requirement has no product linked");
        }
        Supplier supplier = product.getSupplier();
        if (supplier == null) {
            throw new IllegalStateException("Product has no supplier on file; set one before requesting a purchase");
        }

        PurchaseOrder order = new PurchaseOrder();
        order.setPoNumber("PO-" + System.currentTimeMillis());
        order.setSupplier(supplier);
        order.setDate(java.time.LocalDate.now());
        order.setStatus("DRAFT");
        order.setProject(requirement.getProject());
        order.setNotes("Auto-generated from project material requirement #" + requirement.getId()
                + " (" + requirement.getProject().getProjectName() + ")");

        BigDecimal unitPrice = product.getCostPrice() != null ? product.getCostPrice() : BigDecimal.ZERO;
        BigDecimal totalPrice = unitPrice.multiply(remaining);
        order.setTotalAmount(totalPrice);
        order = purchaseOrderRepository.save(order);

        PurchaseOrderItem item = new PurchaseOrderItem();
        item.setPurchaseOrder(order);
        item.setProduct(product);
        item.setQuantity(remaining.intValue());
        item.setUnitPrice(unitPrice);
        item.setTotalPrice(totalPrice);
        purchaseOrderItemRepository.save(item);

        requirement.setPurchaseOrder(order);
        materialRequirementRepository.save(requirement);

        if (currentUser != null) {
            notificationService.dispatch(
                    "Purchase Requested",
                    "Purchase order " + order.getPoNumber() + " created for " + product.getName(),
                    "PROJECT",
                    currentUser.getId(),
                    "/purchases/orders/" + order.getId());
        }
        return order;
    }

    // =====================================================================
    // Project-scoped stock movements (stock entry / stock reduce) + purchase summary
    // =====================================================================

    /** All inventory movements (in/out) recorded against this project, newest first. */
    public List<InventoryTransaction> getMaterialTransactions(Long projectId) {
        return inventoryTransactionRepository.findByProjectIdOrderByDateDesc(projectId);
    }

    /**
     * Records a stock entry (inbound: PURCHASE/OPENING/ADJUSTMENT/PROJECT_RETURN) or a stock
     * reduction (outbound: CONSUMPTION) against this project's inventory. Delegates the actual
     * stock math to InventoryService, tags the transaction with the project, and keeps the
     * matching material-requirement's issued/returned counters in sync so the planning table stays honest.
     */
    @Transactional
    public InventoryTransaction recordMaterialTransaction(Long projectId, InventoryTransaction tx) {
        Project project = getProjectById(projectId);
        if (tx.getProduct() == null || tx.getProduct().getId() == null) {
            throw new IllegalStateException("A product is required to record a stock movement");
        }
        Product product = productRepository.findById(tx.getProduct().getId())
                .orElseThrow(() -> new RuntimeException("Product not found"));
        if (tx.getQuantity() == null || tx.getQuantity() <= 0) {
            throw new IllegalStateException("Quantity must be greater than zero");
        }
        tx.setProduct(product);
        tx.setProject(project);
        InventoryTransaction saved = inventoryService.processTransaction(tx);

        // Keep the project's material-requirement counters aligned with what actually moved.
        materialRequirementRepository.findByProjectIdOrderByIdAsc(projectId).stream()
                .filter(r -> r.getProduct() != null && r.getProduct().getId().equals(product.getId()))
                .findFirst()
                .ifPresent(req -> {
                    BigDecimal qty = BigDecimal.valueOf(saved.getQuantity());
                    String type = saved.getType();
                    if ("CONSUMPTION".equals(type)) {
                        req.setIssuedQty(nz(req.getIssuedQty()).add(qty));
                        req.setConsumedQty(nz(req.getConsumedQty()).add(qty));
                    } else if ("PROJECT_RETURN".equals(type)) {
                        req.setReturnedQty(nz(req.getReturnedQty()).add(qty));
                    }
                    materialRequirementRepository.save(req);
                });
        return saved;
    }

    private BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /** Aggregates this project's inbound PURCHASE movements per product into a purchase-summary list. */
    public List<Map<String, Object>> getMaterialPurchaseSummary(Long projectId) {
        List<InventoryTransaction> purchases = inventoryTransactionRepository.findByTypeAndProjectId("PURCHASE", projectId);
        Map<Long, Map<String, Object>> byProduct = new java.util.LinkedHashMap<>();
        for (InventoryTransaction tx : purchases) {
            Product p = tx.getProduct();
            if (p == null) continue;
            BigDecimal unitCost = p.getCostPrice() != null ? p.getCostPrice()
                    : (p.getPurchasePrice() != null ? p.getPurchasePrice()
                    : (p.getPrice() != null ? p.getPrice() : BigDecimal.ZERO));
            BigDecimal qty = BigDecimal.valueOf(tx.getQuantity());
            Map<String, Object> row = byProduct.computeIfAbsent(p.getId(), k -> {
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("productId", p.getId());
                m.put("productName", p.getName());
                m.put("materialCode", p.getMaterialCode());
                m.put("unit", p.getUnit());
                m.put("totalQty", BigDecimal.ZERO);
                m.put("totalValue", BigDecimal.ZERO);
                m.put("entries", 0);
                m.put("lastPurchaseDate", null);
                return m;
            });
            row.put("totalQty", ((BigDecimal) row.get("totalQty")).add(qty));
            row.put("totalValue", ((BigDecimal) row.get("totalValue")).add(unitCost.multiply(qty)));
            row.put("entries", ((Integer) row.get("entries")) + 1);
            Object last = row.get("lastPurchaseDate");
            if (tx.getDate() != null && (last == null || tx.getDate().isAfter((java.time.LocalDateTime) last))) {
                row.put("lastPurchaseDate", tx.getDate());
            }
        }
        return new java.util.ArrayList<>(byProduct.values());
    }

    /**
     * Material actually consumed on this project's tasks — one row per usage record, carrying which
     * product, how much, on which task, and who reported using it. This is the "material → task → person"
     * traceability the Project Command Center surfaces (data comes from task_material_usage, recorded by
     * field employees while executing tasks). Newest first.
     */
    public List<Map<String, Object>> getTaskMaterialUsage(Long projectId) {
        return taskMaterialUsageRepository.findByTaskProjectIdOrderByUsedAtDesc(projectId).stream()
                .map(u -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    Product p = u.getProduct();
                    Task t = u.getTask();
                    m.put("id", u.getId());
                    m.put("productId", p != null ? p.getId() : null);
                    m.put("productName", p != null ? p.getName() : null);
                    m.put("materialCode", p != null ? p.getMaterialCode() : null);
                    m.put("quantityUsed", u.getQuantityUsed());
                    m.put("unit", u.getUnit() != null ? u.getUnit() : (p != null ? p.getUnit() : null));
                    m.put("usedById", u.getUsedBy() != null ? u.getUsedBy().getId() : null);
                    m.put("usedByName", u.getUsedBy() != null ? u.getUsedBy().getName() : null);
                    m.put("usedAt", u.getUsedAt());
                    m.put("remarks", u.getRemarks());
                    m.put("taskId", t != null ? t.getId() : null);
                    m.put("taskName", t != null ? t.getTaskName() : null);
                    m.put("taskStatus", t != null ? t.getStatus() : null);
                    return m;
                })
                .collect(java.util.stream.Collectors.toList());
    }

    // =====================================================================
    // Daily log children (employees present / materials used / photos+videos)
    // =====================================================================

    public Map<String, Object> getDailyLogDetail(Long logId) {
        ProjectDailyLog log = dailyLogRepository.findById(logId)
                .orElseThrow(() -> new RuntimeException("Daily log not found"));
        return Map.of(
                "log", log,
                "employees", dailyLogEmployeeRepository.findByDailyLogId(logId),
                "materials", dailyLogMaterialRepository.findByDailyLogId(logId),
                "media", dailyLogMediaRepository.findByDailyLogId(logId));
    }

    public ProjectDailyLogEmployee addDailyLogEmployee(Long logId, ProjectDailyLogEmployee entry) {
        entry.setDailyLog(dailyLogRepository.findById(logId)
                .orElseThrow(() -> new RuntimeException("Daily log not found")));
        return dailyLogEmployeeRepository.save(entry);
    }

    public ProjectDailyLogMaterial addDailyLogMaterial(Long logId, ProjectDailyLogMaterial entry) {
        entry.setDailyLog(dailyLogRepository.findById(logId)
                .orElseThrow(() -> new RuntimeException("Daily log not found")));
        return dailyLogMaterialRepository.save(entry);
    }

    public ProjectDailyLogMedia addDailyLogMedia(Long logId, ProjectDailyLogMedia entry) {
        entry.setDailyLog(dailyLogRepository.findById(logId)
                .orElseThrow(() -> new RuntimeException("Daily log not found")));
        return dailyLogMediaRepository.save(entry);
    }

    // =====================================================================
    // Customer approval workflow
    // =====================================================================

    public ProjectCustomerApproval decideApproval(Long approvalId, boolean approve, String remarks, User currentUser) {
        ProjectCustomerApproval approval = approvalRepository.findById(approvalId)
                .orElseThrow(() -> new RuntimeException("Customer approval not found"));
        approval.setStatus(approve ? "APPROVED" : "REJECTED");
        approval.setApprovalDate(java.time.LocalDateTime.now());
        if (remarks != null) {
            approval.setRemarks(remarks);
        }
        ProjectCustomerApproval saved = approvalRepository.save(approval);

        ProjectActivityLog activity = new ProjectActivityLog();
        activity.setProject(saved.getProject());
        activity.setUser(currentUser);
        activity.setRole(currentUser != null ? currentUser.getName() : "Customer");
        activity.setDescription(saved.getApprovalType() + " was " + (approve ? "approved" : "rejected")
                + (remarks != null && !remarks.isBlank() ? ": " + remarks : ""));
        activityLogRepository.save(activity);

        User pm = saved.getProject().getProjectManager();
        if (pm != null) {
            notificationService.dispatch(
                    saved.getApprovalType() + (approve ? " Approved" : " Rejected"),
                    "Customer " + (approve ? "approved" : "rejected") + " " + saved.getApprovalType()
                            + " on " + saved.getProject().getProjectName(),
                    "PROJECT",
                    pm.getId(),
                    "/projects/" + saved.getProject().getId());
        }
        return saved;
    }

    // =====================================================================
    // Progress rollup
    // =====================================================================

    public Map<String, Object> getProgress(Long projectId) {
        Project project = getProjectById(projectId);
        List<ProjectPhase> phases = phaseRepository.findByProjectIdOrderBySequenceAsc(projectId);
        List<ProjectRoom> rooms = roomRepository.findByPhaseProjectId(projectId);
        List<Task> tasks = taskRepository.findByProjectId(projectId);
        List<ProjectMaterialRequirement> materials = materialRequirementRepository.findByProjectIdOrderByIdAsc(projectId);

        double phasePct = phases.isEmpty() ? 0 : phases.stream()
                .mapToInt(p -> p.getCompletionPercentage() == null ? 0 : p.getCompletionPercentage())
                .average().orElse(0);
        double roomPct = rooms.isEmpty() ? 0 : rooms.stream()
                .mapToInt(r -> r.getCompletionPercentage() == null ? 0 : r.getCompletionPercentage())
                .average().orElse(0);
        long completedTasks = tasks.stream().filter(t -> "COMPLETED".equalsIgnoreCase(t.getStatus())).count();
        double taskPct = tasks.isEmpty() ? 0 : (completedTasks * 100.0 / tasks.size());

        BigDecimal totalRequired = materials.stream().map(ProjectMaterialRequirement::getRequiredQty)
                .filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalIssued = materials.stream().map(ProjectMaterialRequirement::getIssuedQty)
                .filter(java.util.Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
        double materialPct = totalRequired.compareTo(BigDecimal.ZERO) == 0 ? 0
                : totalIssued.multiply(BigDecimal.valueOf(100))
                        .divide(totalRequired, 2, java.math.RoundingMode.HALF_UP).doubleValue();

        BigDecimal budget = project.getBudget() != null ? project.getBudget() : BigDecimal.ZERO;
        BigDecimal spent = project.getActualCost() != null ? project.getActualCost()
                : (project.getSpentAmount() != null ? project.getSpentAmount() : BigDecimal.ZERO);
        double financialPct = budget.compareTo(BigDecimal.ZERO) == 0 ? 0
                : spent.multiply(BigDecimal.valueOf(100)).divide(budget, 2, java.math.RoundingMode.HALF_UP).doubleValue();

        double overallPct = java.util.List.of(phasePct, roomPct, taskPct, materialPct).stream()
                .mapToDouble(Double::doubleValue).average().orElse(0);

        Map<String, Object> progress = new java.util.LinkedHashMap<>();
        progress.put("overallPercent", Math.round(overallPct));
        progress.put("phasePercent", Math.round(phasePct));
        progress.put("roomPercent", Math.round(roomPct));
        progress.put("taskPercent", Math.round(taskPct));
        progress.put("materialPercent", Math.round(materialPct));
        progress.put("financialPercent", Math.round(financialPct));
        return progress;
    }

    /**
     * Live progress dashboard for a single project: overall %, work-item status counts,
     * delayed/inspection counts, room/floor/phase completion, and a per-floor breakdown.
     * "Floor" is computed here by grouping rooms on floorName within a phase (no Floor entity).
     */
    public Map<String, Object> getProgressDashboard(Long projectId) {
        Project project = getProjectById(projectId);
        List<ProjectPhase> phases = phaseRepository.findByProjectIdOrderBySequenceAsc(projectId);
        List<ProjectRoom> rooms = roomRepository.findByPhaseProjectId(projectId);
        List<ProjectRoomItem> items = roomItemRepository.findByRoomPhaseProjectId(projectId);

        long completedTasks = items.stream().filter(i -> "COMPLETED".equalsIgnoreCase(i.getStatus())).count();
        long inProgressTasks = items.stream().filter(i -> "IN_PROGRESS".equalsIgnoreCase(i.getStatus())
                || "STARTED".equalsIgnoreCase(i.getStatus())).count();
        long inspectionPending = items.stream().filter(i -> "INSPECTION".equalsIgnoreCase(i.getStatus())).count();
        long cancelledTasks = items.stream().filter(i -> "CANCELLED".equalsIgnoreCase(i.getStatus())).count();
        long delayedTasks = items.stream().filter(ProjectRoomItem::isDelayed).count();
        long pendingTasks = items.size() - completedTasks - inProgressTasks - inspectionPending - cancelledTasks;
        if (pendingTasks < 0) pendingTasks = 0;

        long completedRooms = rooms.stream().filter(r -> "COMPLETED".equalsIgnoreCase(r.getStatus())).count();
        long completedPhases = phases.stream().filter(p -> "COMPLETED".equalsIgnoreCase(p.getStatus())).count();

        // Which rooms have at least one delayed item (for delayed-rooms / delayed-phases counts).
        java.util.Set<Long> delayedRoomIds = items.stream().filter(ProjectRoomItem::isDelayed)
                .map(i -> i.getRoom() != null ? i.getRoom().getId() : null)
                .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());

        // Floor breakdown: group rooms by (phase, floorName). floorName null -> "General".
        java.util.Map<String, List<ProjectRoom>> floorGroups = new java.util.LinkedHashMap<>();
        java.util.Map<String, String> floorPhaseName = new java.util.HashMap<>();
        for (ProjectRoom r : rooms) {
            ProjectPhase ph = r.getPhase();
            String phaseName = ph != null ? ph.getName() : "";
            Long phaseId = ph != null ? ph.getId() : 0L;
            String floor = (r.getFloorName() != null && !r.getFloorName().isBlank()) ? r.getFloorName() : "General";
            String key = phaseId + "|" + floor;
            floorGroups.computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(r);
            floorPhaseName.put(key, phaseName);
        }
        List<Map<String, Object>> floors = new java.util.ArrayList<>();
        long completedFloors = 0;
        long delayedFloors = 0;
        for (Map.Entry<String, List<ProjectRoom>> e : floorGroups.entrySet()) {
            List<ProjectRoom> fr = e.getValue();
            int pct = fr.isEmpty() ? 0 : (int) Math.round(fr.stream()
                    .mapToInt(r -> r.getCompletionPercentage() == null ? 0 : r.getCompletionPercentage())
                    .average().orElse(0));
            boolean allDone = !fr.isEmpty() && fr.stream().allMatch(r -> "COMPLETED".equalsIgnoreCase(r.getStatus()));
            boolean delayed = fr.stream().anyMatch(r -> delayedRoomIds.contains(r.getId()));
            if (allDone) completedFloors++;
            if (delayed) delayedFloors++;
            String floorName = e.getKey().substring(e.getKey().indexOf('|') + 1);
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("phaseName", floorPhaseName.get(e.getKey()));
            row.put("floorName", floorName);
            row.put("progress", pct);
            row.put("roomCount", fr.size());
            row.put("completed", allDone);
            row.put("delayed", delayed);
            floors.add(row);
        }

        long delayedPhases = rooms.stream()
                .filter(r -> delayedRoomIds.contains(r.getId()))
                .map(r -> r.getPhase() != null ? r.getPhase().getId() : null)
                .filter(java.util.Objects::nonNull).distinct().count();

        Map<String, Object> d = new java.util.LinkedHashMap<>();
        d.put("overallProgress", project.getProgress() == null ? 0 : project.getProgress());
        d.put("projectStatus", project.getStatus());
        d.put("totalTasks", items.size());
        d.put("completedTasks", completedTasks);
        d.put("pendingTasks", pendingTasks);
        d.put("inProgressTasks", inProgressTasks);
        d.put("delayedTasks", delayedTasks);
        d.put("inspectionPending", inspectionPending);
        d.put("totalRooms", rooms.size());
        d.put("completedRooms", completedRooms);
        d.put("delayedRooms", delayedRoomIds.size());
        d.put("totalFloors", floorGroups.size());
        d.put("completedFloors", completedFloors);
        d.put("delayedFloors", delayedFloors);
        d.put("totalPhases", phases.size());
        d.put("completedPhases", completedPhases);
        d.put("delayedPhases", delayedPhases);
        d.put("floors", floors);
        return d;
    }

    // =====================================================================
    // Module dashboard
    // =====================================================================

    public Map<String, Object> getModuleDashboard() {
        List<Project> allProjects = projectRepository.findAll();
        java.time.LocalDate today = java.time.LocalDate.now();

        long total = allProjects.size();
        long running = allProjects.stream().filter(p -> "RUNNING".equalsIgnoreCase(p.getStatus())).count();
        long completed = allProjects.stream().filter(p -> "COMPLETED".equalsIgnoreCase(p.getStatus())).count();
        long active = allProjects.stream()
                .filter(p -> p.getStatus() == null || !java.util.Set.of("COMPLETED", "CLOSED", "CANCELLED").contains(p.getStatus().toUpperCase()))
                .count();
        long delayed = allProjects.stream()
                .filter(p -> p.getEndDate() != null && p.getEndDate().isBefore(today)
                        && !"COMPLETED".equalsIgnoreCase(p.getStatus()) && !"CANCELLED".equalsIgnoreCase(p.getStatus()))
                .count();

        long todaysTasks = taskRepository.findTasksDueToday(today).size();
        long pendingTasks = taskRepository.countByStatusNot("COMPLETED");

        BigDecimal totalBudget = allProjects.stream().map(Project::getBudget).filter(java.util.Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalExpenses = allProjects.stream()
                .map(p -> p.getActualCost() != null ? p.getActualCost()
                        : (p.getSpentAmount() != null ? p.getSpentAmount() : BigDecimal.ZERO))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalProfit = totalBudget.subtract(totalExpenses);

        BigDecimal pendingPayments = invoiceRepository.findAll().stream()
                .filter(inv -> !"PAID".equalsIgnoreCase(inv.getStatus()) && !"CANCELLED".equalsIgnoreCase(inv.getStatus()))
                .map(inv -> inv.getTotalAmount() != null ? inv.getTotalAmount() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // Money still to collect: per project the larger of open invoice balances and quote value minus payments.
        BigDecimal pendingToCollect = allPending().values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);

        Map<String, Object> dashboard = new java.util.LinkedHashMap<>();
        dashboard.put("pendingToCollect", pendingToCollect);
        dashboard.put("totalProjects", total);
        dashboard.put("runningProjects", running);
        dashboard.put("activeProjects", active);
        dashboard.put("completedProjects", completed);
        dashboard.put("delayedProjects", delayed);
        dashboard.put("todaysTasks", todaysTasks);
        dashboard.put("pendingTasks", pendingTasks);
        dashboard.put("budget", totalBudget);
        dashboard.put("expenses", totalExpenses);
        dashboard.put("profit", totalProfit);
        dashboard.put("pendingPayments", pendingPayments);
        return dashboard;
    }

    // =====================================================================
    // Reports
    // =====================================================================

    public List<Map<String, Object>> reportDelayedProjects() {
        java.time.LocalDate today = java.time.LocalDate.now();
        return projectRepository.findAll().stream()
                .filter(p -> p.getEndDate() != null && p.getEndDate().isBefore(today)
                        && !"COMPLETED".equalsIgnoreCase(p.getStatus()) && !"CANCELLED".equalsIgnoreCase(p.getStatus()))
                .map(p -> {
                    Map<String, Object> row = new java.util.LinkedHashMap<>();
                    row.put("projectId", p.getId());
                    row.put("projectCode", p.getProjectCode());
                    row.put("projectName", p.getProjectName());
                    row.put("expectedEndDate", p.getEndDate());
                    row.put("daysDelayed", java.time.temporal.ChronoUnit.DAYS.between(p.getEndDate(), today));
                    row.put("status", p.getStatus());
                    return row;
                }).toList();
    }

    public List<Map<String, Object>> reportBudgetVsActual() {
        return projectRepository.findAll().stream().map(p -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            BigDecimal budget = p.getBudget() != null ? p.getBudget() : BigDecimal.ZERO;
            BigDecimal actual = p.getActualCost() != null ? p.getActualCost()
                    : (p.getSpentAmount() != null ? p.getSpentAmount() : BigDecimal.ZERO);
            row.put("projectId", p.getId());
            row.put("projectName", p.getProjectName());
            row.put("budget", budget);
            row.put("actualCost", actual);
            row.put("variance", budget.subtract(actual));
            return row;
        }).toList();
    }

    public List<Map<String, Object>> reportProfitAnalysis() {
        return projectRepository.findAll().stream().map(p -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("projectId", p.getId());
            row.put("projectName", p.getProjectName());
            row.put("budget", p.getBudget());
            row.put("profit", p.getProfit());
            return row;
        }).toList();
    }

    public List<Map<String, Object>> reportMaterialConsumption(Long projectId) {
        List<ProjectMaterialRequirement> materials = projectId != null
                ? materialRequirementRepository.findByProjectIdOrderByIdAsc(projectId)
                : materialRequirementRepository.findAll();
        return materials.stream().map(m -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("projectId", m.getProject().getId());
            row.put("productName", m.getProduct() != null ? m.getProduct().getName() : null);
            row.put("requiredQty", m.getRequiredQty());
            row.put("issuedQty", m.getIssuedQty());
            row.put("consumedQty", m.getConsumedQty());
            row.put("remainingQty", m.getRemainingQty());
            return row;
        }).toList();
    }

    public List<Map<String, Object>> reportLabourCost() {
        return contractorProjectRepository.findAll().stream().map(cp -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("projectId", cp.getProject().getId());
            row.put("projectName", cp.getProject().getProjectName());
            row.put("contractorName", cp.getContractor().getName());
            row.put("dailyRate", cp.getContractor().getDailyRate());
            row.put("status", cp.getStatus());
            return row;
        }).toList();
    }

    public List<Map<String, Object>> reportEmployeePerformance() {
        return projectTeamRepository.findAll().stream()
                .collect(java.util.stream.Collectors.groupingBy(ProjectTeam::getEmployee))
                .entrySet().stream().map(e -> {
                    Map<String, Object> row = new java.util.LinkedHashMap<>();
                    row.put("employeeId", e.getKey().getId());
                    row.put("employeeName", e.getKey().getName());
                    row.put("assignedProjects", e.getValue().size());
                    return row;
                }).toList();
    }

    public List<Map<String, Object>> reportContractorPerformance() {
        return contractorRepository.findAll().stream().map(c -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("contractorId", c.getId());
            row.put("contractorName", c.getName());
            row.put("performanceRating", c.getPerformanceRating());
            row.put("assignedProjects", contractorProjectRepository.findByContractorId(c.getId()).size());
            return row;
        }).toList();
    }

    // =====================================================================
    // Generate phases / rooms / tasks / materials from the linked BOQ
    // =====================================================================

    public Map<String, Object> generateFromBoq(Long projectId) {
        return reconcileProjectWithBoq(projectId, null);
    }

    /**
     * People (employees + contractors) working on this project, aggregated from task assignments —
     * one row per resource with their task counts, roles and how many are still open. Powers the
     * Resources → Labour panel in the Command Center.
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getProjectResources(Long projectId) {
        List<TaskAssignment> all = taskAssignmentRepository.findByTaskProjectId(projectId);
        Map<String, List<TaskAssignment>> byResource = new java.util.LinkedHashMap<>();
        for (TaskAssignment a : all) {
            if (a.getResourceId() == null) continue;
            String type = a.getResourceType() != null ? a.getResourceType() : "EMPLOYEE";
            byResource.computeIfAbsent(type + "#" + a.getResourceId(), k -> new java.util.ArrayList<>()).add(a);
        }
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (List<TaskAssignment> group : byResource.values()) {
            TaskAssignment first = group.get(0);
            String type = first.getResourceType() != null ? first.getResourceType() : "EMPLOYEE";
            Long resourceId = first.getResourceId();
            long active = group.stream().filter(a -> !java.util.Set.of("COMPLETED", "CANCELLED", "REJECTED").contains(a.getStatus())).count();
            java.util.Set<String> roles = new java.util.LinkedHashSet<>();
            group.forEach(a -> { if (a.getRole() != null && !a.getRole().isBlank()) roles.add(a.getRole()); });
            String name;
            try { name = workforceResourceService.displayName(type, resourceId); }
            catch (Exception e) { name = (first.getEmployee() != null ? first.getEmployee().getName() : "Unknown"); }

            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("resourceType", type);
            row.put("resourceId", resourceId);
            row.put("name", name);
            row.put("taskCount", group.size());
            row.put("activeTaskCount", active);
            row.put("completedTaskCount", group.size() - active);
            row.put("roles", new java.util.ArrayList<>(roles));
            rows.add(row);
        }
        rows.sort((a, b) -> {
            int t = String.valueOf(a.get("resourceType")).compareTo(String.valueOf(b.get("resourceType")));
            if (t != 0) return t;
            return Integer.compare((int) b.get("taskCount"), (int) a.get("taskCount"));
        });
        return rows;
    }

    /**
     * Approved quotations belonging to this project's lead — the candidate scopes the Phases tab
     * lets a PM build from. Each carries its own BOQ; the one currently linked to the project is
     * flagged so the picker can show "Current".
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getAvailableQuotations(Long projectId) {
        Project project = getProjectById(projectId);
        Long leadId = project.getLead() != null ? project.getLead().getId() : null;
        Long currentBoqId = project.getBoq() != null ? project.getBoq().getId() : null;
        if (leadId == null) return java.util.List.of();
        return quotationRepository.findByLeadIdOrderByCreatedAtDesc(leadId).stream()
                .filter(q -> "APPROVED".equalsIgnoreCase(q.getStatus()) && q.getBoq() != null)
                .map(q -> {
                    Map<String, Object> m = new java.util.LinkedHashMap<>();
                    m.put("id", q.getId());
                    m.put("quotationNumber", q.getQuotationNumber());
                    m.put("revisionNumber", q.getRevisionNumber());
                    m.put("grandTotal", q.getGrandTotal());
                    Map<String, Object> b = new java.util.LinkedHashMap<>();
                    b.put("id", q.getBoq().getId());
                    b.put("boqNumber", q.getBoq().getBoqNumber());
                    b.put("revisionNumber", q.getBoq().getRevisionNumber());
                    m.put("boq", b);
                    m.put("isCurrent", q.getBoq().getId().equals(currentBoqId));
                    return m;
                })
                .toList();
    }

    /**
     * Re-point the project at a chosen approved quotation (and its BOQ), then reconcile
     * phases/rooms/materials from it. Lets a PM adopt a revised-and-approved scope after the
     * project was already created. Reuses the idempotent {@link #reconcileProjectWithBoq}.
     */
    @Transactional
    public Map<String, Object> generateFromQuotation(Long projectId, Long quotationId, User user) {
        Project project = getProjectById(projectId);
        Quotation quotation = quotationRepository.findById(quotationId)
                .orElseThrow(() -> new IllegalArgumentException("Quotation not found"));
        if (!"APPROVED".equalsIgnoreCase(quotation.getStatus())) {
            throw new IllegalStateException("Only an approved quotation can be used to build the project.");
        }
        if (quotation.getBoq() == null) {
            throw new IllegalStateException("This quotation has no BOQ to build from.");
        }
        Long projectLeadId = project.getLead() != null ? project.getLead().getId() : null;
        Long quotationLeadId = quotation.getLead() != null ? quotation.getLead().getId() : null;
        if (projectLeadId != null && quotationLeadId != null && !projectLeadId.equals(quotationLeadId)) {
            throw new IllegalStateException("That quotation belongs to a different lead than this project.");
        }
        project.setQuotation(quotation);
        project.setBoq(quotation.getBoq());
        projectRepository.save(project);
        return reconcileProjectWithBoq(projectId, user);
    }

    /**
     * Safely re-runnable reconciliation between a Project and its currently-linked BOQ (whichever
     * revision {@code project.getBoq()} points at). Replaces the old one-way, non-idempotent
     * generate-from-BOQ logic: phases/rooms/items/tasks are now updated (not just created once),
     * disabled BOQ phases/items cancel their tasks and release reserved material instead of being
     * silently ignored, and material requirements are recomputed from scratch each run instead of
     * being additively incremented (which used to double-count on a second run).
     */
    @Transactional
    public Map<String, Object> reconcileProjectWithBoq(Long projectId, User user) {
        // The single "Project Execution" task replaces per-item tasks: rebuild the structure
        // (rooms/items/materials) WITHOUT tasks, then refresh the execution checklist from the BOQ.
        Map<String, Object> result = reconcileProjectWithBoq(projectId, user, false);
        seedExecutionChecklist(projectId);
        return result;
    }

    /** Template code of the one shared execution task each project gets. */
    public static final String EXECUTION_TEMPLATE_CODE = "TT_PM_EXECUTION";
    /** Name of the checklist on the execution task that mirrors the BOQ work-items. */
    public static final String WORK_ITEMS_CHECKLIST = "Work Items";

    /** The project's single, non-cancelled "Project Execution" task (or null before it's created). */
    public Task findExecutionTask(Long projectId) {
        return taskRepository.findByProjectId(projectId).stream()
                .filter(t -> t.getTaskTemplate() != null
                        && EXECUTION_TEMPLATE_CODE.equals(t.getTaskTemplate().getCode()))
                .filter(t -> !"CANCELLED".equals(t.getStatus()))
                .findFirst().orElse(null);
    }

    /**
     * Seed the execution task's "Work Items" checklist from the project's BOQ items — one tickable
     * line per item, showing its quantity and room/floor. Idempotent: does nothing if the checklist
     * already exists, so it's safe to call on creation and on a manual "Generate from BOQ".
     */
    @Transactional
    public void seedExecutionChecklist(Long projectId) {
        seedExecutionChecklist(projectId, false);
    }

    /** {@code refresh=true} (a quote change) updates an existing checklist instead of leaving it alone. */
    @Transactional
    public void seedExecutionChecklist(Long projectId, boolean refresh) {
        // Projects tracked by Category → Product work lines don't use the old BOQ "Work Items" checklist.
        if (workLineRepository.existsByProjectIdAndIsDeletedFalse(projectId)) return;
        Task exec = findExecutionTask(projectId);
        if (exec == null) return;
        Boq boq = exec.getProject() != null ? exec.getProject().getBoq() : null;
        if (boq == null) return;
        List<String> lines = new java.util.ArrayList<>();
        for (BoqItem item : boqItemRepository.findByBoqId(boq.getId())) {
            if (Boolean.FALSE.equals(item.getIsActive())) continue;
            StringBuilder sb = new StringBuilder(item.getItemName() != null ? item.getItemName() : "Work item");
            if (item.getQuantity() != null) {
                sb.append(" — ").append(item.getQuantity().stripTrailingZeros().toPlainString());
                if (item.getUnit() != null && !item.getUnit().isBlank()) sb.append(' ').append(item.getUnit());
            }
            String loc = java.util.stream.Stream.of(item.getRoomName(), item.getFloorName())
                    .filter(s -> s != null && !s.isBlank())
                    .collect(java.util.stream.Collectors.joining(", "));
            if (!loc.isBlank()) sb.append(" (").append(loc).append(')');
            lines.add(sb.toString());
        }
        if (refresh) taskChecklistService.syncNamedChecklist(exec, WORK_ITEMS_CHECKLIST, lines);
        else if (!lines.isEmpty()) taskChecklistService.seedNamedChecklist(exec, WORK_ITEMS_CHECKLIST, lines);
    }

    /** Thumbnail for an execution item: the quoted line's photo, else its catalogue product's photo. */
    private String executionItemImage(ProjectRoomItem it) {
        if (it.getBoqItemId() == null) return null;
        BoqItem line = boqItemRepository.findById(it.getBoqItemId()).orElse(null);
        if (line == null) return null;
        if (line.getImageUrl() != null && !line.getImageUrl().isBlank()) return line.getImageUrl();
        if (line.getProductId() == null) return null;
        return productRepository.findById(line.getProductId())
                .map(com.arudra.crm.entity.Product::getImageUrl)
                .filter(u -> !u.isBlank())
                .orElse(null);
    }

    /**
     * Read-only context shown on the shared execution task so the team has everything in one place:
     * project + customer, the BOQ rooms/items (sizes &amp; locations), the planned materials, and the
     * site measurements (dimensions). Flat primitive maps only — no entity graph to serialize.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getExecutionContext(Long projectId) {
        Project project = projectRepository.findById(projectId).orElse(null);
        if (project == null) return java.util.Map.of();
        Map<String, Object> info = new java.util.LinkedHashMap<>();
        info.put("projectCode", project.getProjectCode());
        info.put("projectName", project.getProjectName());
        info.put("hasQuotation", project.getQuotation() != null);
        info.put("status", project.getStatus());
        info.put("progress", project.getProgress());
        info.put("startDate", project.getStartDate());
        info.put("endDate", project.getEndDate());

        Customer c = project.getCustomer();
        if (c != null) {
            Map<String, Object> cm = new java.util.LinkedHashMap<>();
            cm.put("name", c.getName());
            cm.put("phone", c.getPhone());
            cm.put("email", c.getEmail());
            cm.put("city", c.getCity());
            info.put("customer", cm);
        }

        // BOQ rooms → items (name, description, size = qty + unit, location = floor/room).
        List<Map<String, Object>> rooms = new java.util.ArrayList<>();
        for (ProjectRoom room : roomRepository.findByPhaseProjectId(projectId)) {
            List<ProjectRoomItem> items = roomItemRepository.findByRoomIdOrderByIdAsc(room.getId());
            if (items.isEmpty()) continue;
            Map<String, Object> rm = new java.util.LinkedHashMap<>();
            rm.put("room", room.getRoomName());
            rm.put("floor", room.getFloorName());
            rm.put("roomType", room.getRoomType());
            List<Map<String, Object>> itemList = new java.util.ArrayList<>();
            for (ProjectRoomItem it : items) {
                Map<String, Object> im = new java.util.LinkedHashMap<>();
                im.put("name", it.getItemName());
                im.put("description", it.getDescription());
                im.put("quantity", it.getQuantity());
                im.put("unit", it.getUnit());
                im.put("status", it.getStatus());
                im.put("progress", it.getProgress());
                im.put("imageUrl", executionItemImage(it));
                itemList.add(im);
            }
            rm.put("items", itemList);
            rooms.add(rm);
        }
        info.put("rooms", rooms);

        // Planned materials for the project.
        List<Map<String, Object>> materials = new java.util.ArrayList<>();
        for (ProjectMaterialRequirement r : materialRequirementRepository.findByProjectIdOrderByIdAsc(projectId)) {
            Map<String, Object> mm = new java.util.LinkedHashMap<>();
            mm.put("product", r.getProduct() != null ? r.getProduct().getName() : null);
            mm.put("quantity", r.getRequiredQty());
            mm.put("unit", r.getUnit());
            materials.add(mm);
        }
        info.put("materials", materials);

        // Site measurement dimensions from the linked lead.
        List<Map<String, Object>> measRooms = new java.util.ArrayList<>();
        Long leadId = project.getLead() != null ? project.getLead().getId() : null;
        if (leadId != null) {
            for (Measurement m : measurementRepository.findByLeadId(leadId)) {
                for (MeasurementRoom mr : measurementRoomRepository.findByMeasurementId(m.getId())) {
                    Map<String, Object> x = new java.util.LinkedHashMap<>();
                    x.put("room", mr.getRoomName());
                    x.put("roomType", mr.getRoomType());
                    x.put("floor", mr.getFloorNumber());
                    x.put("length", mr.getLength());
                    x.put("width", mr.getWidth());
                    x.put("height", mr.getHeight());
                    x.put("floorArea", mr.getFloorArea());
                    measRooms.add(x);
                }
            }
        }
        info.put("measurements", measRooms);

        // Customer payments on the project, newest first — with the date, mode, reference, the employee's note
        // and the receipt, so the task can show a full "what the customer paid" report. Rejected ones stay in
        // the list (marked) but don't count towards any total.
        List<Map<String, Object>> payments = new java.util.ArrayList<>();
        java.math.BigDecimal collectedPending = java.math.BigDecimal.ZERO;
        java.math.BigDecimal collectedConfirmed = java.math.BigDecimal.ZERO;
        for (CustomerPayment pay : customerPaymentRepository.findByProjectIdAndIsDeletedFalseOrderByPaymentDateDesc(projectId)) {
            Map<String, Object> pm = new java.util.LinkedHashMap<>();
            pm.put("id", pay.getId());
            pm.put("amount", pay.getAmount());
            pm.put("status", pay.getStatus());
            pm.put("date", pay.getPaymentDate());
            pm.put("recordedAt", pay.getCreatedAt());
            pm.put("method", pay.getPaymentMethod());
            pm.put("reference", pay.getReferenceNumber());
            pm.put("note", pay.getRemarks());
            pm.put("receiptUrl", pay.getProofUrl());
            pm.put("collectedBy", pay.getCollectedBy() != null ? pay.getCollectedBy().getName() : null);
            payments.add(pm);
            if (pay.getAmount() != null) {
                if ("PENDING_APPROVAL".equalsIgnoreCase(pay.getStatus())) collectedPending = collectedPending.add(pay.getAmount());
                else if ("CONFIRMED".equalsIgnoreCase(pay.getStatus())) collectedConfirmed = collectedConfirmed.add(pay.getAmount());
            }
        }
        info.put("payments", payments);
        info.put("collectedPending", collectedPending);
        info.put("collectedConfirmed", collectedConfirmed);
        // Order value (approved quote, else the project budget); balanceDue = after verified payments only,
        // pendingToCollect = still to ask the customer for, also counting money already handed over and
        // waiting for the office to verify.
        java.math.BigDecimal contractValue = project.getQuotation() != null && project.getQuotation().getGrandTotal() != null
                && project.getQuotation().getGrandTotal().signum() > 0
                ? project.getQuotation().getGrandTotal() : project.getBudget();
        info.put("contractValue", contractValue);
        info.put("balanceDue", contractValue != null ? contractValue.subtract(collectedConfirmed).max(java.math.BigDecimal.ZERO) : null);
        info.put("pendingToCollect", contractValue != null
                ? contractValue.subtract(collectedConfirmed).subtract(collectedPending).max(java.math.BigDecimal.ZERO) : null);
        return info;
    }

    /**
     * @param generateTasks when {@code false}, builds phases/rooms/work-items/materials from the BOQ
     *        but creates NO tasks and touches no existing task — used at automatic project creation,
     *        where projects deliberately get no automatic tasks. Manual "Generate from BOQ" passes true.
     */
    @Transactional
    public Map<String, Object> reconcileProjectWithBoq(Long projectId, User user, boolean generateTasks) {
        Project project = getProjectById(projectId);
        Boq boq = project.getBoq();
        if (boq == null) {
            throw new IllegalStateException("This project has no BOQ linked yet — link one before generating phases/rooms/tasks.");
        }
        Counters counters = new Counters();

        List<BoqItem> allItems = boqItemRepository.findByBoqId(boq.getId());
        List<BoqPhase> boqPhases = boqPhaseRepository.findByBoqIdOrderBySequenceAsc(boq.getId());
        for (BoqPhase boqPhase : boqPhases) {
            List<BoqItem> items = allItems.stream()
                    .filter(i -> i.getPhase() != null && i.getPhase().getId().equals(boqPhase.getId()))
                    .toList();
            reconcilePhaseBucket(project, boqPhase, items, counters, generateTasks);
        }
        // Items with no BOQ phase — the norm for measurement-generated BOQs, which carry floor/room
        // structure but no phases. Bucketed under a default project phase so generation still
        // produces rooms/tasks/materials instead of silently doing nothing.
        List<BoqItem> unphased = allItems.stream().filter(i -> i.getPhase() == null).toList();
        if (!unphased.isEmpty()) {
            reconcilePhaseBucket(project, null, unphased, counters, generateTasks);
        }

        // Work items whose sheet line was deleted outright no longer count either.
        java.util.Set<Long> sheetLineIds = new java.util.HashSet<>();
        allItems.forEach(i -> sheetLineIds.add(i.getId()));
        for (ProjectRoomItem work : roomItemRepository.findByRoomPhaseProjectId(projectId)) {
            if (work.getBoqItemId() == null || sheetLineIds.contains(work.getBoqItemId())
                    || "CANCELLED".equalsIgnoreCase(work.getStatus())) continue;
            if (boqItemRepository.existsById(work.getBoqItemId())) continue; // a line of another sheet — leave it
            work.setStatus("CANCELLED");
            roomItemRepository.save(work);
            counters.itemsCancelled++;
        }

        // Newly generated items start at 0% — recompute every room so stale room/phase/project
        // percentages settle to the real rollup (a full pass here, incremental everywhere else).
        for (ProjectRoom room : roomRepository.findByPhaseProjectId(projectId)) {
            recalcRoom(room);
        }

        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("phasesCreated", counters.phasesCreated);
        result.put("roomsCreated", counters.roomsCreated);
        result.put("tasksCreated", counters.tasksCreated);
        result.put("tasksCancelled", counters.tasksCancelled);
        result.put("tasksReactivated", counters.tasksReactivated);
        result.put("materialsCreated", counters.materialsCreated);
        result.put("materialsReleased", counters.materialsReleased);
        result.put("itemsCreated", counters.itemsCreated);
        result.put("itemsCancelled", counters.itemsCancelled);
        return result;
    }

    /** Supply-list rows that came from matching quote lines to products, not from BOQ material lines. */
    public static boolean isQuoteLinkedRequirement(ProjectMaterialRequirement r) {
        String remarks = r.getRemarks();
        return remarks != null && (remarks.startsWith("Auto-linked from quote") || remarks.startsWith("Linked from quote")
                || remarks.startsWith("Added by quote change"));
    }

    /** Name of the auto-created project phase that holds BOQ items not assigned to any BOQ phase. */
    private static final String DEFAULT_PHASE_NAME = "General Works";

    private static class Counters {
        int phasesCreated, roomsCreated, tasksCreated, tasksCancelled, tasksReactivated, materialsCreated, materialsReleased,
                itemsCreated, itemsCancelled;
    }

    /** Reconciles one phase bucket: a real BoqPhase, or (boqPhase == null) the default bucket for unphased items.
     *  {@code generateTasks=false} builds rooms/items/materials only — no task is created, reactivated or cancelled. */
    private void reconcilePhaseBucket(Project project, BoqPhase boqPhase, List<BoqItem> items, Counters counters, boolean generateTasks) {
        ProjectPhase phase;
        boolean phaseActive;
        if (boqPhase != null) {
            phase = phaseRepository.findByProjectIdAndBoqPhaseId(project.getId(), boqPhase.getId()).orElse(null);
            if (phase == null) {
                phase = new ProjectPhase();
                phase.setProject(project);
                phase.setBoqPhaseId(boqPhase.getId());
                phase.setStatus("PLANNING");
                counters.phasesCreated++;
            }
            phase.setName(boqPhase.getPhaseName());
            phase.setSequence(boqPhase.getSequence());
            phase.setBudget(boqPhase.getBudget());
            phaseActive = !Boolean.FALSE.equals(boqPhase.getIsActive());
        } else {
            phase = phaseRepository.findByProjectIdOrderBySequenceAsc(project.getId()).stream()
                    .filter(p -> p.getBoqPhaseId() == null && DEFAULT_PHASE_NAME.equals(p.getName()))
                    .findFirst().orElse(null);
            if (phase == null) {
                phase = new ProjectPhase();
                phase.setProject(project);
                phase.setName(DEFAULT_PHASE_NAME);
                phase.setSequence(0);
                phase.setStatus("PLANNING");
                counters.phasesCreated++;
            }
            phaseActive = true;
        }
        phase = phaseRepository.save(phase);

            // Recompute this phase's material requirements from scratch (replace, not add) so re-running is idempotent.
            Map<Long, BigDecimal> requiredByProduct = new java.util.LinkedHashMap<>();
            Map<Long, String> unitByProduct = new java.util.LinkedHashMap<>();
            Map<Long, Product> productByProductId = new java.util.LinkedHashMap<>();

            for (BoqItem boqItem : items) {
                boolean itemActive = phaseActive && !Boolean.FALSE.equals(boqItem.getIsActive());

                if (!itemActive) {
                    // Out of the quote: its work item stops counting toward progress (kept, for history).
                    for (ProjectRoomItem dropped : roomItemRepository.findByRoomPhaseProjectIdAndBoqItemId(project.getId(), boqItem.getId())) {
                        if (!"CANCELLED".equalsIgnoreCase(dropped.getStatus())) {
                            dropped.setStatus("CANCELLED");
                            roomItemRepository.save(dropped);
                            counters.itemsCancelled++;
                        }
                    }
                    if (generateTasks) {
                        Task existingTask = taskRepository.findByGeneratedFromBoqItemId(boqItem.getId()).orElse(null);
                        if (existingTask != null && !"CANCELLED".equals(existingTask.getStatus())) {
                            existingTask.setStatus("CANCELLED");
                            taskRepository.save(existingTask);
                            counters.tasksCancelled++;
                            if (existingTask.getAssignedEmployee() != null) {
                                notificationService.dispatch("Task Cancelled",
                                        "\"" + existingTask.getTaskName() + "\" was cancelled following a BOQ scope change.",
                                        "TASK", existingTask.getAssignedEmployee().getId(), "/tasks/" + existingTask.getId());
                            }
                        }
                    }
                    continue;
                }

                // Category → product quotes have no rooms: their category becomes the work area.
                String roomName = notBlank(boqItem.getRoomName()) ? boqItem.getRoomName()
                        : notBlank(boqItem.getCategory()) ? boqItem.getCategory() : "General";
                ProjectRoom room = roomRepository.findByPhaseIdAndRoomName(phase.getId(), roomName).orElse(null);
                if (room == null) {
                    room = new ProjectRoom();
                    room.setPhase(phase);
                    room.setRoomName(roomName);
                    room.setFloorName(boqItem.getFloorName());
                    counters.roomsCreated++;
                }
                // Room type ("Bedroom", "Kitchen") only exists on the measurement — carry it through so
                // the project's phase → room tree matches what was measured on site. Set on every run so
                // rooms created before this existed get filled in too.
                if (room.getRoomType() == null && boqItem.getMeasurementRoomId() != null) {
                    MeasurementRoom source = measurementRoomRepository
                            .findById(boqItem.getMeasurementRoomId()).orElse(null);
                    if (source != null) {
                        room.setRoomType(source.getRoomType());
                    }
                }
                if (room.getFloorName() == null) {
                    room.setFloorName(boqItem.getFloorName());
                }
                room = roomRepository.save(room);

                // Looked up across the whole project, so a line moved to another room on the sheet moves
                // its work item (and its progress) instead of leaving it behind and adding a duplicate.
                ProjectRoomItem roomItem = roomItemRepository.findByRoomPhaseProjectIdAndBoqItemId(project.getId(), boqItem.getId())
                        .stream().findFirst().orElse(null);
                if (roomItem == null) {
                    roomItem = new ProjectRoomItem();
                    roomItem.setRoom(room);
                    roomItem.setBoqItemId(boqItem.getId());
                    counters.itemsCreated++;
                } else if (!roomItem.getRoom().getId().equals(room.getId())) {
                    roomItem.setRoom(room);
                }
                if ("CANCELLED".equalsIgnoreCase(roomItem.getStatus())) {
                    int pct = roomItem.getProgress() == null ? 0 : roomItem.getProgress();
                    roomItem.setStatus(pct >= 100 ? "COMPLETED" : pct > 0 ? "IN_PROGRESS" : "PENDING");
                }
                roomItem.setItemType(boqItem.getCategory() != null ? boqItem.getCategory().toUpperCase() : "CUSTOM");
                roomItem.setItemName(boqItem.getItemName());
                roomItem.setDescription(boqItem.getDescription());
                roomItem.setQuantity(boqItem.getQuantity());
                roomItem.setUnit(boqItem.getUnit());
                roomItemRepository.save(roomItem);

                // Projects get no automatic tasks — skip all task creation/reactivation unless a PM
                // explicitly asked to generate them (generateTasks). Rooms/items/materials still build.
                if (generateTasks) {
                    Task task = taskRepository.findByGeneratedFromBoqItemId(boqItem.getId()).orElse(null);
                    if (task == null) {
                        task = new Task();
                        task.setProject(project);
                        task.setPhase(phase);
                        task.setRoom(room);
                        task.setTaskName(boqItem.getItemName());
                        task.setDescription(boqItem.getDescription());
                        task.setPriority("MEDIUM");
                        task.setStatus("PENDING");
                        task.setGeneratedFromBoqItemId(boqItem.getId());
                        taskRepository.save(task);
                        taskChecklistService.ensureDefaultChecklist(task);
                        counters.tasksCreated++;
                    } else {
                        task.setTaskName(boqItem.getItemName());
                        task.setDescription(boqItem.getDescription());
                        if ("CANCELLED".equals(task.getStatus())) {
                            task.setStatus("PENDING");
                            counters.tasksReactivated++;
                            if (task.getAssignedEmployee() != null) {
                                notificationService.dispatch("Task Reactivated",
                                        "\"" + task.getTaskName() + "\" is back in scope following a BOQ change.",
                                        "TASK", task.getAssignedEmployee().getId(), "/tasks/" + task.getId());
                            }
                        }
                        taskRepository.save(task);
                    }
                }

                for (BoqItemMaterial material : boqItemMaterialRepository.findByItemId(boqItem.getId())) {
                    if (material.getProduct() == null) continue;
                    BigDecimal qty = material.supplyQuantity() != null ? material.supplyQuantity() : BigDecimal.ZERO;
                    requiredByProduct.merge(material.getProduct().getId(), qty, BigDecimal::add);
                    unitByProduct.putIfAbsent(material.getProduct().getId(), material.getUnit());
                    productByProductId.putIfAbsent(material.getProduct().getId(), material.getProduct());
                }
            }

            // Replace each requirement's requiredQty with the freshly-recomputed sum (not additive), and
            // release any now-unneeded reservation when a requirement drops to zero. The default bucket
            // also adopts project-level (phase-less) rows — e.g. the material list inherited from an
            // approved quotation at conversion — instead of duplicating them per product.
            ProjectPhase finalPhase = phase;
            boolean defaultBucket = boqPhase == null;
            List<ProjectMaterialRequirement> existingRequirements = materialRequirementRepository.findByProjectIdOrderByIdAsc(project.getId()).stream()
                    .filter(r -> (r.getPhase() != null && r.getPhase().getId().equals(finalPhase.getId()))
                            || (defaultBucket && r.getPhase() == null))
                    .toList();
            for (ProjectMaterialRequirement requirement : existingRequirements) {
                Long productId = requirement.getProduct().getId();
                // Rows linked from the quote lines by name (Supply & Install) aren't BOQ materials — this
                // recompute would zero them. They are kept up to date by quote changes instead.
                if (!requiredByProduct.containsKey(productId) && isQuoteLinkedRequirement(requirement)) continue;
                requirement.setPhase(finalPhase);
                BigDecimal previousRequired = requirement.getRequiredQty() != null ? requirement.getRequiredQty() : BigDecimal.ZERO;
                BigDecimal newRequired = requiredByProduct.remove(productId);
                if (newRequired == null) newRequired = BigDecimal.ZERO;
                requirement.setRequiredQty(newRequired);
                if (newRequired.compareTo(BigDecimal.ZERO) == 0 && requirement.getReservedQty() != null
                        && requirement.getReservedQty().compareTo(BigDecimal.ZERO) > 0) {
                    inventoryService.releaseReservation(productId, requirement.getReservedQty().intValue(),
                            "PROJECT_MATERIAL_REQUIREMENT", requirement.getId());
                    requirement.setReservedQty(BigDecimal.ZERO);
                    requirement.setRemarks("No longer required (BOQ change) — reservation released.");
                    counters.materialsReleased++;
                } else if (newRequired.compareTo(previousRequired) > 0) {
                    // Scope increased (e.g. a phase was reactivated) — best-effort reserve the delta;
                    // a missing warehouse/stock shortage shouldn't fail the whole reconciliation.
                    try {
                        inventoryService.reserveStock(productId, newRequired.subtract(previousRequired).intValue(),
                                "PROJECT_MATERIAL_REQUIREMENT", requirement.getId());
                    } catch (Exception ignored) {
                        requirement.setRemarks("Additional stock could not be auto-reserved — check availability.");
                    }
                }
                materialRequirementRepository.save(requirement);
            }
            for (Map.Entry<Long, BigDecimal> entry : requiredByProduct.entrySet()) {
                ProjectMaterialRequirement requirement = new ProjectMaterialRequirement();
                requirement.setProject(project);
                requirement.setPhase(finalPhase);
                requirement.setProduct(productByProductId.get(entry.getKey()));
                requirement.setRequiredQty(entry.getValue());
                requirement.setUnit(unitByProduct.get(entry.getKey()));
                materialRequirementRepository.save(requirement);
                counters.materialsCreated++;
            }
    }

    public Map<String, Object> getCommandCenterStats(Long projectId) {
        Project project = getProjectById(projectId);
        
        List<Task> allTasks = taskRepository.findByProjectId(projectId);
        long pendingTasks = allTasks.stream().filter(t -> "PENDING".equalsIgnoreCase(t.getStatus())).count();
        long inProgressTasks = allTasks.stream().filter(t -> "IN_PROGRESS".equalsIgnoreCase(t.getStatus())).count();
        long completedTasks = allTasks.stream().filter(t -> "COMPLETED".equalsIgnoreCase(t.getStatus())).count();
        long delayedTasks = allTasks.stream().filter(t -> t.getDueDate() != null && t.getDueDate().isBefore(java.time.LocalDate.now()) && !"COMPLETED".equalsIgnoreCase(t.getStatus())).count();
        
        List<ProjectIssue> issues = issueRepository.findByProjectId(projectId);
        long openIssues = issues.stream().filter(i -> !"CLOSED".equalsIgnoreCase(i.getStatus())).count();
        long criticalIssues = issues.stream().filter(i -> "CRITICAL".equalsIgnoreCase(i.getPriority()) && !"CLOSED".equalsIgnoreCase(i.getStatus())).count();
        
        List<ProjectCustomerApproval> approvals = approvalRepository.findByProjectId(projectId);
        long pendingApprovals = approvals.stream().filter(a -> "PENDING".equalsIgnoreCase(a.getStatus())).count();
        
        java.time.LocalDate today = java.time.LocalDate.now();
        List<ProjectDailyLogEmployee> liveEmployees = new java.util.ArrayList<>();
        List<ProjectDailyLog> dailyLogs = dailyLogRepository.findByProjectIdOrderByLogDateDesc(projectId);
        for (ProjectDailyLog log : dailyLogs) {
            if (log.getLogDate() != null && log.getLogDate().equals(today)) {
                liveEmployees.addAll(dailyLogEmployeeRepository.findByDailyLogId(log.getId()));
            }
        }
        
        List<ProjectTeam> teamMembers = projectTeamRepository.findByProjectId(projectId);
        List<ProjectMaterialRequirement> materials = materialRequirementRepository.findByProjectIdOrderByIdAsc(projectId);
        
        List<SiteVisit> visitsToday = siteVisitRepository.findByProjectIdAndIsDeletedFalseOrderByScheduledDateDesc(projectId).stream()
                .filter(v -> v.getScheduledDate() != null && v.getScheduledDate().isEqual(today))
                .toList();

        String health = "EXCELLENT";
        if (criticalIssues > 0 || delayedTasks > 5) {
            health = "CRITICAL";
        } else if (openIssues > 3 || delayedTasks > 0) {
            health = "WARNING";
        } else if (openIssues > 0) {
            health = "GOOD";
        }

        Map<String, Object> stats = new java.util.LinkedHashMap<>();
        stats.put("project", project);
        stats.put("health", health);
        
        stats.put("tasks", Map.of(
            "total", allTasks.size(),
            "pending", pendingTasks,
            "inProgress", inProgressTasks,
            "completed", completedTasks,
            "delayed", delayedTasks
        ));
        
        stats.put("issues", Map.of(
            "total", issues.size(),
            "open", openIssues,
            "critical", criticalIssues
        ));
        
        stats.put("approvals", Map.of(
            "total", approvals.size(),
            "pending", pendingApprovals
        ));
        
        stats.put("todayManpower", liveEmployees.size());
        stats.put("teamMembers", teamMembers);
        stats.put("pendingMaterials", materials.stream().filter(m -> 
            m.getRequiredQty() != null && (m.getIssuedQty() == null || m.getRequiredQty().compareTo(m.getIssuedQty()) > 0)
        ).count());
        stats.put("siteVisitsToday", visitsToday.size());
        
        return stats;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
