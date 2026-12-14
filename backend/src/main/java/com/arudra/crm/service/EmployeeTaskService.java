package com.arudra.crm.service;

import com.arudra.crm.annotation.LogActivity;
import com.arudra.crm.dto.workforce.AssignResourceRequest;
import com.arudra.crm.entity.*;
import com.arudra.crm.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Business logic for the mobile Employee Task & Work Execution module. Kept separate from
 * TaskService (which backs the existing desktop CRUD/Kanban endpoints) so the new accept/start/
 * pause/complete/progress/issue/material/checkin flows can't regress the desktop module.
 */
@Service
public class EmployeeTaskService {

    /** Employees can't pick or join tasks themselves — the office assigns work (admins are exempt). */
    @org.springframework.beans.factory.annotation.Value("${app.tasks.employee-pick-enabled:false}")
    private boolean employeePickEnabled;

    private void requirePickAllowed(User employee) {
        if (!employeePickEnabled && !isAdminUser(employee)) {
            throw new IllegalStateException("Picking tasks is turned off. Your manager assigns work to you.");
        }
    }

    @Autowired private TaskMentionService mentionService;
    @Autowired
    private ProjectWorkService projectWorkService;

    @Autowired
    private QuotationShareService quotationShareService;

    @Autowired
    private TaskRepository taskRepository;

    // @Lazy: ProjectFilesService -> CallRecordingService -> EmployeeTaskService would otherwise be a startup cycle.
    @Autowired
    @org.springframework.context.annotation.Lazy
    private ProjectFilesService projectFilesService;

    @Autowired
    private com.arudra.crm.repository.ProjectDocumentRepository projectDocumentRepository;
    @Autowired
    private TaskAssignmentRepository assignmentRepository;
    @Autowired
    private TaskChecklistRepository checklistRepository;
    @Autowired
    private TaskChecklistItemRepository checklistItemRepository;
    @Autowired
    private TaskCommentRepository commentRepository;
    @Autowired
    private TaskAttachmentRepository attachmentRepository;
    @Autowired
    private TaskProgressUpdateRepository progressUpdateRepository;
    @Autowired
    private TaskIssueRepository issueRepository;
    @Autowired
    private TaskMaterialUsageRepository materialUsageRepository;
    @Autowired
    private TaskCheckInRepository checkInRepository;
    @Autowired
    private ProjectRoomItemRepository roomItemRepository;
    @Autowired
    private ProjectRepository projectRepository;

    @Autowired
    private com.arudra.crm.repository.ProjectConversionRequestRepository conversionRequestRepository;
    @Autowired
    private ProductRepository productRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private ContractorRepository contractorRepository;
    @Autowired
    private WorkforceResourceService workforceResourceService;
    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private NotificationService notificationService;
    @Autowired
    private WorkflowTriggerService workflowTriggerService;
    @Autowired
    private org.springframework.context.ApplicationEventPublisher eventPublisher;
    @Autowired
    private TaskEligibilityService taskEligibilityService;
    @Autowired
    private AssignmentSettingsRepository assignmentSettingsRepository;
    @Autowired
    private TaskPoolNotifier taskPoolNotifier;
    @Autowired
    private EmployeeTimeService employeeTimeService;
    @Autowired
    private TaskCancelRequestService taskCancelRequestService;
    @Autowired
    private TaskGenerationService taskGenerationService;
    @Autowired
    private QuotationRepository quotationRepository;
    @Autowired
    private com.arudra.crm.repository.LeadRepository leadRepository;
    @Autowired
    private com.arudra.crm.repository.LeadDocumentRepository leadDocumentRepository;
    @Autowired
    @org.springframework.context.annotation.Lazy
    private QuotationService quotationService;
    @Autowired
    @org.springframework.context.annotation.Lazy
    private QuoteWorkspaceService quoteWorkspaceService;
    @Autowired
    private BoqRepository boqRepository;
    @Autowired
    @org.springframework.context.annotation.Lazy
    private ProjectService projectService;
    @Autowired
    @org.springframework.context.annotation.Lazy
    private FinanceService financeService;
    @Autowired
    @org.springframework.context.annotation.Lazy
    private ProjectQuoteChangeService projectQuoteChangeService;
    @Autowired
    private ProjectActivityLogRepository projectActivityLogRepository;
    @Autowired
    private com.arudra.crm.repository.BundleRepository bundleRepository;
    @Autowired
    private com.arudra.crm.repository.CustomerRepository customerRepository;
    @Autowired
    private com.arudra.crm.repository.InvoiceRepository invoiceRepository;
    @Autowired
    private com.arudra.crm.repository.BundleEventRepository bundleEventRepository;
    @Autowired
    @org.springframework.context.annotation.Lazy
    private BundleService bundleService;

    @Autowired
    private TaskLifecycleService taskLifecycle;

    private static final List<String> ACTIVE_ASSIGNMENT_STATUSES =
            List.of("ASSIGNED", "ACCEPTED", "IN_PROGRESS", "PAUSED", "WAITING_MATERIAL", "REWORK", "COMPLETED");

    /**
     * Once work is done a task is locked from further field updates, so an employee re-opening a
     * completed task can no longer keep posting progress/photos/issues/material (which polluted the
     * record). Locked when EITHER this employee's own assignment is COMPLETED (submitted, awaiting
     * manager approval) OR the whole task is manager-approved/closed. A manager "reject → REWORK"
     * moves the assignment out of COMPLETED and the task to REWORK, which unlocks it again.
     */
    private void assertTaskEditableBy(Long taskId, User employee) {
        assignmentRepository.findByTaskIdAndEmployeeId(taskId, employee.getId()).ifPresent(a -> {
            if ("COMPLETED".equals(a.getStatus())) {
                throw new IllegalStateException("You've already completed this task — it's awaiting manager approval "
                        + "and can't be updated until a manager requests rework.");
            }
        });
        Task t = getTask(taskId);
        if ("COMPLETED".equals(t.getStatus()) || "CANCELLED".equals(t.getStatus())) {
            throw new IllegalStateException("This task is " + t.getStatus().toLowerCase().replace('_', ' ')
                    + " and can no longer be updated.");
        }
    }

    // ---------------------------------------------------------------- Home / list / detail

    public Map<String, Object> getHome(User employee) {
        List<TaskAssignment> mine = activeAssignments(employee.getId());
        LocalDate today = LocalDate.now();

        TodoFilter todo = new TodoFilter();
        List<Task> tasks = mine.stream().map(TaskAssignment::getTask).distinct()
                .filter(todo::shows).filter(t -> isClosed(t) || !todo.parked(t)).collect(Collectors.toList());
        // Only ACTIVE work counts as due/overdue/upcoming/pending; submitted or closed work never does.
        java.util.Map<Long, String> myStatus = new HashMap<>();
        for (TaskAssignment a : mine) myStatus.putIfAbsent(a.getTask().getId(), a.getStatus());
        java.util.function.Predicate<Task> open = t -> TaskLifecycleService.isOpenForEmployee(t, myStatus.get(t.getId()));
        long overdue = tasks.stream().filter(open).filter(t -> isOverdue(t, today)).count();
        long dueToday = tasks.stream().filter(open).filter(t -> today.equals(t.getDueDate())).count();
        long upcoming = tasks.stream().filter(open).filter(t -> t.getDueDate() != null && t.getDueDate().isAfter(today)).count();
        long completedToday = tasks.stream().filter(t -> today.equals(t.getCompletedDate())).count();
        LocalDate weekStart = today.with(java.time.DayOfWeek.MONDAY);
        long completedThisWeek = tasks.stream()
                .filter(t -> t.getCompletedDate() != null && !t.getCompletedDate().isBefore(weekStart))
                .count();
        long pending = tasks.stream().filter(open).count();

        Map<String, Object> home = new HashMap<>();
        home.put("availableCount", getAvailablePool(employee).stream().filter(c -> c.get("pickedBy") == null).count());
        home.put("dueToday", dueToday);
        home.put("overdue", overdue);
        home.put("upcoming", upcoming);
        home.put("completedToday", completedToday);
        home.put("completedThisWeek", completedThisWeek);
        home.put("pending", pending);
        home.put("todaysTasks", tasks.stream()
                .filter(t -> open.test(t) && (today.equals(t.getDueDate()) || isOverdue(t, today)))
                .map(t -> toCard(t, employee.getId()))
                .collect(Collectors.toList()));
        return home;
    }

    public List<Map<String, Object>> getMyTasks(User employee, String status, String search) {
        List<TaskAssignment> mine = assignmentRepository.findByEmployeeId(employee.getId());
        // Tasks the employee was taken off (only CANCELLED/REJECTED rows left) aren't theirs any more.
        java.util.Set<Long> stillMine = mine.stream()
                .filter(a -> !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()))
                .map(a -> a.getTask().getId())
                .collect(Collectors.toSet());
        // Tasks the office assigned to this employee by hand: they skip the "requirement < 10%" hold-back.
        java.util.Set<Long> byOffice = mine.stream()
                .filter(a -> !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()))
                .filter(a -> a.getAssignedBy() != null && !employee.getId().equals(a.getAssignedBy().getId()))
                .map(a -> a.getTask().getId())
                .collect(Collectors.toSet());
        TodoFilter todo = new TodoFilter();
        return mine.stream()
                .map(TaskAssignment::getTask)
                .distinct()
                .filter(t -> stillMine.contains(t.getId()))
                .filter(t -> todo.shows(t, byOffice.contains(t.getId())))
                .filter(t -> status == null || status.isBlank() || status.equalsIgnoreCase(t.getStatus()))
                .filter(t -> search == null || search.isBlank()
                        || t.getTaskName().toLowerCase().contains(search.toLowerCase())
                        || (t.getProject() != null && t.getProject().getProjectName().toLowerCase().contains(search.toLowerCase())))
                .sorted(Comparator.comparing(Task::getDueDate, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(t -> toCard(t, employee.getId()))
                .collect(Collectors.collectingAndThen(Collectors.toList(), this::attachLeadStages));
    }

    /**
     * Tags lead-task cards with their lead's journey stage (the office's New / Requirement Collected /
     * Quote Building rule) and enquiry type, so the Leads tab can filter like the admin lead page.
     * One query per stage for the whole list, not per card.
     */
    private List<Map<String, Object>> attachLeadStages(List<Map<String, Object>> cards) {
        java.util.Set<Long> ids = cards.stream().map(c -> c.get("leadId")).filter(java.util.Objects::nonNull)
                .map(o -> ((Number) o).longValue()).collect(Collectors.toSet());
        if (ids.isEmpty()) return cards;
        Map<Long, String> stage = new HashMap<>();
        for (String st : com.arudra.crm.repository.LeadSpecification.JOURNEY_STAGES) {
            leadRepository.findAll(org.springframework.data.jpa.domain.Specification
                    .where(com.arudra.crm.repository.LeadSpecification.idIn(ids))
                    .and(com.arudra.crm.repository.LeadSpecification.journeyStage(st)))
                    .forEach(l -> stage.put(l.getId(), st));
        }
        Map<Long, String> enquiry = new HashMap<>();
        leadRepository.findAllById(ids).forEach(l -> enquiry.put(l.getId(), l.getEnquiryType()));
        for (Map<String, Object> c : cards) {
            Object id = c.get("leadId");
            if (id == null) continue;
            long key = ((Number) id).longValue();
            c.put("journeyStage", stage.get(key));
            c.put("enquiryType", enquiry.get(key));
        }
        return cards;
    }

    /**
     * Distinct projects the employee is currently working on, derived from their active task
     * assignments. Each card carries the employee's own task counts and progress on that project —
     * the self-service "My Projects" view. Employee sees only projects they are assigned to.
     */
    public List<Map<String, Object>> getMyProjects(User employee) {
        List<TaskAssignment> mine = activeAssignments(employee.getId());
        Map<Long, List<Task>> byProject = mine.stream()
                .map(TaskAssignment::getTask)
                .filter(t -> t.getProject() != null)
                .distinct()
                .collect(Collectors.groupingBy(t -> t.getProject().getId()));

        List<Map<String, Object>> cards = new ArrayList<>();
        for (List<Task> tasks : byProject.values()) {
            Project project = tasks.get(0).getProject();
            long completed = tasks.stream().filter(t -> "COMPLETED".equals(t.getStatus())).count();
            Map<String, Object> card = new HashMap<>();
            card.put("id", project.getId());
            card.put("projectName", project.getProjectName());
            card.put("location", project.getPropertyAddress());
            card.put("status", project.getStatus());
            card.put("progress", project.getProgress());
            card.put("projectManager", project.getProjectManager() != null ? project.getProjectManager().getName() : null);
            card.put("myTaskCount", tasks.size());
            card.put("myCompletedCount", completed);
            cards.add(card);
        }
        cards.sort(Comparator.comparing(c -> String.valueOf(c.get("projectName")), String.CASE_INSENSITIVE_ORDER));
        return cards;
    }

    /** A task nobody is currently working (no assignment that isn't cancelled/rejected). */
    private boolean isUnassigned(Task task) {
        return assignmentRepository.findByTaskId(task.getId()).stream()
                .noneMatch(a -> !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()));
    }

    /**
     * Active projects the employee is NOT assigned to, each carrying how many UNASSIGNED tasks they
     * can pick up. Powers the portal's "Other Projects" list — employees can browse beyond their own
     * projects and take on open work. Only projects with at least one pickable task are returned.
     */
    public List<Map<String, Object>> getOtherProjects(User employee) {
        java.util.Set<Long> mineProjectIds = activeAssignments(employee.getId()).stream()
                .map(TaskAssignment::getTask)
                .filter(t -> t != null && t.getProject() != null)
                .map(t -> t.getProject().getId())
                .collect(Collectors.toSet());

        List<Map<String, Object>> cards = new ArrayList<>();
        java.util.function.Supplier<Set<Long>> teamIds = memo(() -> projectIdsOnTeam(employee));
        List<Project> candidates = projectRepository.findAll().stream()
                .filter(p -> !mineProjectIds.contains(p.getId()))
                .filter(p -> !"COMPLETED".equals(p.getStatus()) && !"CANCELLED".equals(p.getStatus()))
                .toList();
        // One query for every candidate project's tasks (was one query per project).
        Map<Long, List<Task>> tasksByProject = candidates.isEmpty() ? Map.of()
                : taskRepository.findByProjectIdIn(candidates.stream().map(Project::getId).toList()).stream()
                        .collect(Collectors.groupingBy(t -> t.getProject().getId()));
        for (Project p : candidates) {
            long open = tasksByProject.getOrDefault(p.getId(), List.of()).stream()
                    .filter(t -> !"COMPLETED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus()))
                    .filter(t -> !"LOCKED".equals(t.getStatus()))
                    .filter(this::isUnassigned)
                    .filter(t -> canTake(employee, t, teamIds))
                    .count();
            if (open == 0) continue; // nothing to pick up — don't clutter the list
            Map<String, Object> card = new HashMap<>();
            card.put("id", p.getId());
            card.put("projectName", p.getProjectName());
            card.put("location", p.getPropertyAddress());
            card.put("status", p.getStatus());
            card.put("progress", p.getProgress());
            card.put("projectManager", p.getProjectManager() != null ? p.getProjectManager().getName() : null);
            card.put("openTaskCount", open);
            cards.add(card);
        }
        cards.sort(Comparator.comparing(c -> String.valueOf(c.get("projectName")), String.CASE_INSENSITIVE_ORDER));
        return cards;
    }

    /** The pickable (unassigned, not closed) tasks in a project — what an employee may take on. */
    public List<Map<String, Object>> getProjectOpenTasks(Long projectId, User employee) {
        java.util.function.Supplier<Set<Long>> teamIds = memo(() -> projectIdsOnTeam(employee));
        return taskRepository.findByProjectId(projectId).stream()
                .filter(t -> !"COMPLETED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus()))
                .filter(t -> !"LOCKED".equals(t.getStatus()))
                .filter(this::isUnassigned)
                .filter(t -> canTake(employee, t, teamIds))
                .sorted(Comparator.comparing(Task::getDueDate, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(t -> toCard(t, employee.getId()))
                .collect(Collectors.toList());
    }

    /**
     * An employee picks up an UNASSIGNED task and starts owning it. Guarded so they can only take
     * tasks nobody else holds (per the chosen policy) — self-assigning never displaces another worker.
     * Set ACCEPTED since the employee actively chose it. Managers are notified for accountability.
     */
    @Transactional
    @LogActivity(module = "EMPLOYEE_TASK", action = "SELF_ASSIGN")
    public Task selfAssign(Long taskId, User employee) {
        requirePickAllowed(employee);
        // Pessimistic row lock serializes concurrent picks so only one employee can win a task.
        Task task = taskRepository.findByIdForUpdate(taskId)
                .orElseThrow(() -> new RuntimeException("Task not found"));
        if ("COMPLETED".equals(task.getStatus()) || "CANCELLED".equals(task.getStatus())) {
            throw new IllegalStateException("This task is closed and can't be picked up.");
        }
        if ("LOCKED".equals(task.getStatus())) {
            throw new IllegalStateException("This task is locked until the work it depends on is completed.");
        }
        requireClockedIn(employee);
        if (!canTake(employee, task)) {
            throw new IllegalStateException(taskEligibilityService.ineligibleReason(employee, task));
        }
        if (!isUnassigned(task)) {
            throw new IllegalStateException("This task was already picked by another employee.");
        }

        // Picking a task you were taken off earlier reuses that row instead of stacking a duplicate.
        TaskAssignment a = assignmentRepository.findByTaskIdAndEmployeeId(taskId, employee.getId())
                .filter(x -> "CANCELLED".equals(x.getStatus()) || "REJECTED".equals(x.getStatus()))
                .orElseGet(TaskAssignment::new);
        a.setAssignedDate(LocalDateTime.now());
        a.setStartedAt(null);
        a.setCompletedAt(null);
        a.setHoldExtendedAt(null);
        a.setTask(task);
        a.setResourceType(ResourceType.EMPLOYEE);
        a.setResourceId(employee.getId());
        a.setEmployee(employee);
        a.setAssignedBy(employee);
        a.setRole("Owner"); // first picker owns the task (matters for OWNER_APPROVAL completion)
        a.setStatus("ACCEPTED");
        a.setAcceptedAt(LocalDateTime.now());
        assignmentRepository.save(a);

        task.setAssignedEmployee(employee); // mirror primary pointer for display/back-compat
        Task saved = recomputeAndSave(task);
        for (Long mgr : managersForTask(task)) {
            notificationService.dispatch("Task picked up",
                    employee.getName() + " picked up \"" + task.getTaskName() + "\".", "TASK", mgr,
                    task.getProject() != null ? "/projects/" + task.getProject().getId() : null);
        }
        return saved;
    }

    /**
     * A second (and further) employee joins an already-owned collaborative task. Single-employee
     * tasks can't be joined. Consumes one capacity slot and is eligibility-gated like a pick.
     */
    @Transactional
    @LogActivity(module = "EMPLOYEE_TASK", action = "JOIN")
    public Task joinTask(Long taskId, User employee) {
        requirePickAllowed(employee);
        Task task = taskRepository.findByIdForUpdate(taskId)
                .orElseThrow(() -> new RuntimeException("Task not found"));
        if ("COMPLETED".equals(task.getStatus()) || "CANCELLED".equals(task.getStatus())) {
            throw new IllegalStateException("This task is closed and can't be joined.");
        }
        String type = task.getAssignmentType();
        boolean collaborative = "MULTIPLE_EMPLOYEES".equals(type) || "TEAM".equals(type);
        if (!collaborative) {
            throw new IllegalStateException("This is a single-person task and can't be joined.");
        }
        if (isUnassigned(task)) {
            throw new IllegalStateException("No one has started this task yet — use Pick & Start instead.");
        }
        requireClockedIn(employee);
        if (!canTake(employee, task)) {
            throw new IllegalStateException(taskEligibilityService.ineligibleReason(employee, task));
        }

        // Re-activate a prior cancelled/rejected assignment rather than stacking duplicate rows.
        TaskAssignment existing = assignmentRepository.findByTaskIdAndEmployeeId(taskId, employee.getId()).orElse(null);
        if (existing != null && !"CANCELLED".equals(existing.getStatus()) && !"REJECTED".equals(existing.getStatus())) {
            throw new IllegalStateException("You're already on this task.");
        }

        TaskAssignment a = existing != null ? existing : new TaskAssignment();
        a.setTask(task);
        a.setResourceType(ResourceType.EMPLOYEE);
        a.setResourceId(employee.getId());
        a.setEmployee(employee);
        a.setAssignedBy(employee);
        a.setRole("Participant");
        a.setStatus("ACCEPTED");
        a.setAcceptedAt(LocalDateTime.now());
        assignmentRepository.save(a);

        Task saved = recomputeAndSave(task);
        for (Long mgr : managersForTask(task)) {
            notificationService.dispatch("Task joined",
                    employee.getName() + " joined \"" + task.getTaskName() + "\".", "TASK", mgr,
                    task.getProject() != null ? "/projects/" + task.getProject().getId() : null);
        }
        return saved;
    }

    // ---------------------------------------------------------------- Helpers: join requests / add helper

    /** Only an employee who is clocked in may pick up or join work (admins are exempt). */
    private void requireClockedIn(User employee) {
        if (isAdminUser(employee)) return;
        if (!employeeTimeService.isClockedIn(employee)) {
            throw new IllegalStateException("Clock in first - you can only take a task while you are clocked in.");
        }
    }

    private boolean isActiveAssignment(TaskAssignment a) {
        return !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus());
    }

    private boolean isAdminUser(User u) {
        return u != null && u.getRoles() != null && u.getRoles().stream()
                .anyMatch(r -> "ROLE_ADMIN".equalsIgnoreCase(r.getName()));
    }

    /**
     * May this user add helpers / decide join requests? Admins, the first picker (Owner) and the team the
     * admin assigned. Helpers who were added or joined later ("Participant") cannot add more people.
     */
    private boolean canManageTeam(Task task, User user) {
        if (user == null) return false;
        if (isAdminUser(user)) return true;
        return assignmentRepository.findByTaskId(task.getId()).stream()
                .anyMatch(a -> isActiveAssignment(a) && !"Participant".equals(a.getRole())
                        && a.getEmployee() != null && user.getId().equals(a.getEmployee().getId()));
    }

    private boolean onTask(Long taskId, Long employeeId) {
        return assignmentRepository.findByTaskId(taskId).stream()
                .anyMatch(a -> isActiveAssignment(a) && a.getEmployee() != null && employeeId.equals(a.getEmployee().getId()));
    }

    /** Adds canManageTeam: whether the viewer may add helpers to this task. */
    private void putJoinInfo(Map<String, Object> detail, Task task, User viewer) {
        detail.put("canManageTeam", canManageTeam(task, viewer));
    }

    /** Everyone on the project team: its managers plus anyone holding an active assignment on one of its tasks. */
    private Set<Long> projectTeamIds(Project project) {
        Set<Long> ids = new HashSet<>();
        if (project == null) return ids;
        if (project.getProjectManager() != null) ids.add(project.getProjectManager().getId());
        if (project.getAssistantManager() != null) ids.add(project.getAssistantManager().getId());
        for (Task t : taskRepository.findByProjectId(project.getId())) {
            if (Boolean.TRUE.equals(t.getIsDeleted()) || "CANCELLED".equals(t.getStatus())) continue;
            for (TaskAssignment a : assignmentRepository.findByTaskId(t.getId())) {
                if (isActiveAssignment(a) && a.getEmployee() != null) ids.add(a.getEmployee().getId());
            }
        }
        return ids;
    }

    /** Puts an employee on the project's shared Execution task as a plain team member (idempotent). */
    @Transactional
    public void addProjectMember(Long projectId, Long userId, User by) {
        assignResources(sharedProjectTask(projectId).getId(), List.of(new com.arudra.crm.dto.workforce.AssignResourceRequest(
                ResourceType.EMPLOYEE, userId, "Team member")), by);
    }

    /** The open task a project's team shares (Execution, else Installation, else any) — also where its chat lives. */
    public Task sharedProjectTask(Long projectId) {
        List<Task> open = taskRepository.findByProjectId(projectId).stream()
                .filter(t -> !Boolean.TRUE.equals(t.getIsDeleted()) && t.getTaskTemplate() != null)
                .filter(t -> !"COMPLETED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus()))
                .toList();
        return open.stream().filter(t -> "TT_PM_EXECUTION".equals(t.getTaskTemplate().getCode())).findFirst()
                .or(() -> open.stream().filter(t -> "TT_PM_INSTALLATION".equals(t.getTaskTemplate().getCode())).findFirst())
                .or(() -> open.stream().findFirst())
                .orElseThrow(() -> new IllegalStateException("This project has no open task to add the person to."));
    }

    /** The project's customer quotation link (/q/{token}) for a team member to send; created on first use. */
    @Transactional
    public Map<String, Object> projectQuotationLink(Long taskId, User viewer) {
        Task task = getTask(taskId);
        if (!isAdminUser(viewer) && !onTask(taskId, viewer.getId())) {
            throw new IllegalStateException("Only people on this task can share its quotation.");
        }
        Project project = task.getProject();
        Quotation q = project == null ? null : project.getQuotation();
        if (q == null) throw new IllegalStateException("This project has no quotation to share.");
        Map<String, Object> out = new HashMap<>(quotationShareService.share(q.getId(), null));
        out.put("quotationNumber", q.getQuotationNumber());
        out.put("customerName", project.getCustomer() != null ? project.getCustomer().getName() : null);
        out.put("customerPhone", project.getCustomer() != null ? project.getCustomer().getPhone() : null);
        out.put("staffName", viewer.getName());
        return out;
    }

    /** Colleagues the manager can add: the project team (everyone, for a task with no project) not already on the task. */
    public List<Map<String, Object>> helperCandidates(Long taskId, User manager) {
        Task task = getTask(taskId);
        if (!canManageTeam(task, manager)) throw new IllegalStateException("Only the task owner or project manager can add helpers.");
        Set<Long> team = task.getProject() == null ? null : projectTeamIds(task.getProject());
        return userRepository.findByRoleNames(List.of("ROLE_EMPLOYEE")).stream()
                .filter(u -> team == null || team.contains(u.getId()))
                .filter(u -> !onTask(taskId, u.getId()))
                .sorted(Comparator.comparing(u -> String.valueOf(u.getName()), String.CASE_INSENSITIVE_ORDER))
                .map(u -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("id", u.getId());
                    m.put("name", u.getName());
                    return m;
                })
                .collect(Collectors.toList());
    }

    /** The owner / PM adds a colleague to the task directly. */
    @Transactional
    @LogActivity(module = "EMPLOYEE_TASK", action = "ADD_HELPER")
    public void addHelper(Long taskId, Long helperUserId, User manager) {
        Task task = taskRepository.findByIdForUpdate(taskId)
                .orElseThrow(() -> new RuntimeException("Task not found"));
        if (!canManageTeam(task, manager)) throw new IllegalStateException("Only the task owner or project manager can add helpers.");
        User helper = userRepository.findById(helperUserId).orElseThrow(() -> new RuntimeException("Employee not found"));
        if (task.getProject() != null && !projectTeamIds(task.getProject()).contains(helperUserId)) {
            throw new IllegalStateException(helper.getName() + " is not on the project team - ask the admin to add them first.");
        }
        addParticipant(task, helper, manager);
        notificationService.dispatch("Added to task", "You were added to \"" + task.getTaskName() + "\".",
                "TASK", helper.getId(), "/employee/tasks/" + taskId);
    }

    /** Shared by approve + add-helper: gives the employee a Participant row (reviving a cancelled one). */
    private void addParticipant(Task task, User employee, User addedBy) {
        if ("COMPLETED".equals(task.getStatus()) || "CANCELLED".equals(task.getStatus())) {
            throw new IllegalStateException("This task is closed.");
        }
        if (onTask(task.getId(), employee.getId())) throw new IllegalStateException(employee.getName() + " is already on this task.");
        TaskAssignment a = assignmentRepository.findByTaskIdAndEmployeeId(task.getId(), employee.getId()).orElseGet(TaskAssignment::new);
        a.setTask(task);
        a.setResourceType(ResourceType.EMPLOYEE);
        a.setResourceId(employee.getId());
        a.setEmployee(employee);
        a.setAssignedBy(addedBy);
        a.setAssignedDate(LocalDateTime.now());
        a.setStartedAt(null);
        a.setCompletedAt(null);
        a.setRole("Participant");
        a.setStatus("ACCEPTED");
        a.setAcceptedAt(LocalDateTime.now());
        assignmentRepository.save(a);
        recomputeAndSave(task);
    }

    // ---------------------------------------------------------------- Capacity

    // ---------------------------------------------------------------- Data-entry hold window

    /**
     * Minutes a quick data-entry lead task may be CLAIMED-but-not-STARTED before it is auto-released
     * back to the shared task board (pool). 0 disables the auto-release. Configurable via
     * assignment_settings (singleton); default 10.
     */
    public int dataEntryHoldMinutes() {
        return assignmentSettingsRepository.findById(AssignmentSettings.SINGLETON_ID)
                .or(() -> assignmentSettingsRepository.findAll().stream().findFirst())
                .map(AssignmentSettings::getDataEntryHoldMinutes)
                .orElse(10);
    }

    /**
     * A "data-entry" lead task is a quick-form workflow task (Collect Requirement / Contact-Follow-up /
     * Qualify / Review) — one that carries a structured completion form. Module-driven field tasks
     * (Site Visit, Measurement, BOQ, Quotation) and non-workflow tasks are never data-entry, so the
     * hold window never touches them.
     */
    public boolean isDataEntryLeadTask(Task task) {
        return task != null && task.getTaskTemplate() != null
                && com.arudra.crm.util.LeadTaskForms.formTypeFor(task.getTaskTemplate().getCode()) != null;
    }

    /**
     * Scans currently-held (claimed-but-not-started) assignments and returns the ids of the data-entry
     * lead tasks whose hold window has expired — the candidates {@link TaskClaimExpiryScheduler} will
     * then release. Runs in a read-only transaction so the lazy {@code Task}/{@code TaskTemplate}
     * proxies on each assignment can initialize (without a session, {@link #isDataEntryLeadTask} would
     * throw {@code LazyInitializationException}). Read-only and cheap; never writes.
     */
    @Transactional(readOnly = true)
    public Set<Long> findExpiredHoldTaskIds(List<String> heldStatuses, int holdMinutes) {
        if (holdMinutes <= 0) return Set.of();
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(holdMinutes);
        Set<Long> candidateTaskIds = new HashSet<>();
        for (TaskAssignment a : assignmentRepository.findByStatusIn(heldStatuses)) {
            if (a.getTask() == null || a.getStartedAt() != null) continue;
            LocalDateTime claimed = claimTimeOf(a);
            if (claimed == null || claimed.isAfter(cutoff)) continue; // still within the window
            if (!isDataEntryLeadTask(a.getTask())) continue;
            candidateTaskIds.add(a.getTask().getId());
        }
        return candidateTaskIds;
    }

    /**
     * The instant the hold countdown is measured from. An explicit extension (worker asked for more
     * time) wins; otherwise the claim time — accepted (self-pick) or assigned (manager).
     */
    private LocalDateTime claimTimeOf(TaskAssignment a) {
        if (a.getHoldExtendedAt() != null) return a.getHoldExtendedAt();
        if ("ACCEPTED".equals(a.getStatus()) && a.getAcceptedAt() != null) return a.getAcceptedAt();
        return a.getAssignedDate();
    }

    /**
     * The moment a held data-entry task will be auto-released back to the board, or null when the
     * countdown doesn't apply (not held, already started, or the feature is disabled). Drives the
     * live countdown timer on the task card. Takes the task's assignments to avoid a re-query.
     */
    private LocalDateTime holdExpiryFor(Task task, List<TaskAssignment> assignments) {
        if (true) return null; // hold timer retired: tasks no longer show a countdown or expire
        int holdMinutes = dataEntryHoldMinutes();
        if (holdMinutes <= 0) return null;
        List<TaskAssignment> active = assignments.stream()
                .filter(a -> !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()))
                .collect(Collectors.toList());
        if (active.isEmpty()) return null;
        boolean beingWorked = active.stream().anyMatch(a -> a.getStartedAt() != null
                || !("ASSIGNED".equals(a.getStatus()) || "ACCEPTED".equals(a.getStatus())));
        if (beingWorked) return null;
        LocalDateTime latestClaim = active.stream()
                .map(this::claimTimeOf)
                .filter(java.util.Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(null);
        return latestClaim == null ? null : latestClaim.plusMinutes(holdMinutes);
    }

    /**
     * Public accessor for other views (e.g. the desktop task board): when this data-entry task will
     * auto-release, or null if the countdown doesn't apply. Pass the task's assignments to avoid a
     * re-query; the helper filters cancelled/rejected itself.
     */
    public LocalDateTime holdExpiresAt(Task task, List<TaskAssignment> assignments) {
        if (!isDataEntryLeadTask(task)) return null;
        return holdExpiryFor(task, assignments);
    }

    /**
     * Grant a fresh hold window on a held-but-not-started data-entry task by moving every active
     * assignment's countdown anchor to now. No-op (returns false) if the task isn't a timed data-entry
     * task, the feature is off, nobody holds it, or it's already started. Used by the worker's
     * "extend time" action and the manager's board control.
     */
    @Transactional
    public boolean extendHoldForTask(Long taskId) {
        Task task = getTask(taskId);
        if (!isDataEntryLeadTask(task) || dataEntryHoldMinutes() <= 0) return false;
        List<TaskAssignment> active = assignmentRepository.findByTaskId(taskId).stream()
                .filter(a -> !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()))
                .collect(Collectors.toList());
        boolean beingWorked = active.stream().anyMatch(a -> a.getStartedAt() != null
                || !("ASSIGNED".equals(a.getStatus()) || "ACCEPTED".equals(a.getStatus())));
        if (active.isEmpty() || beingWorked) return false;
        applyOneDayHold(active);
        return true;
    }

    /** Worker self-extend: verifies the caller holds the task, extends it, returns the refreshed card. */
    @Transactional
    @LogActivity(module = "EMPLOYEE_TASK", action = "EXTEND_HOLD")
    public Map<String, Object> extendHold(Long taskId, User employee) {
        getAssignment(taskId, employee.getId()); // 404 if the caller isn't assigned to this task
        if (!extendHoldForTask(taskId)) {
            throw new IllegalStateException("This task can't be extended — it's already started or isn't a timed task.");
        }
        return toCard(getTask(taskId), employee.getId());
    }

    /**
     * Release a held data-entry lead task back to the task board if it was never started within the
     * hold window. Called by {@link TaskClaimExpiryScheduler}. Row-locks the task and re-verifies the
     * guards (still a data-entry task, still only held-not-started, still past the window) so a task a
     * worker started or completed in the meantime is never yanked away. Returns true if released.
     */
    @Transactional
    @LogActivity(module = "EMPLOYEE_TASK", action = "AUTO_RELEASE")
    public boolean releaseExpiredHold(Long taskId) {
        int holdMinutes = dataEntryHoldMinutes();
        if (holdMinutes <= 0) return false;

        Task task = taskRepository.findByIdForUpdate(taskId).orElse(null);
        if (task == null || !isDataEntryLeadTask(task)) return false;
        if ("COMPLETED".equals(task.getStatus()) || "CANCELLED".equals(task.getStatus())) return false;

        List<TaskAssignment> active = assignmentRepository.findByTaskId(taskId).stream()
                .filter(a -> !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()))
                .collect(Collectors.toList());
        if (active.isEmpty()) return false;

        // Someone is actually working it (started, or moved past the held-not-started statuses)? Keep it.
        boolean beingWorked = active.stream().anyMatch(a -> a.getStartedAt() != null
                || !("ASSIGNED".equals(a.getStatus()) || "ACCEPTED".equals(a.getStatus())));
        if (beingWorked) return false;

        // Re-check the window against the most recent claim, so a fresh re-pick resets the clock.
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(holdMinutes);
        LocalDateTime latestClaim = active.stream()
                .map(this::claimTimeOf)
                .filter(java.util.Objects::nonNull)
                .max(Comparator.naturalOrder())
                .orElse(null);
        if (latestClaim == null || latestClaim.isAfter(cutoff)) return false;

        // Policy: an expired hold never returns the task to the board — it is extended by one day.
        applyOneDayHold(active);
        return true;
    }

    /** Re-anchors the countdown so the hold expires exactly one day from now. */
    private void applyOneDayHold(List<TaskAssignment> active) {
        LocalDateTime anchor = LocalDateTime.now().plusDays(1).minusMinutes(dataEntryHoldMinutes());
        for (TaskAssignment a : active) {
            a.setHoldExtendedAt(anchor);
            assignmentRepository.save(a);
        }
    }

    private String appendRemark(String existing, String note) {
        if (existing == null || existing.isBlank()) return note;
        return existing + " | " + note;
    }

    /**
     * The eligible, AVAILABLE workflow tasks an employee may pick up — the shared Task Pool. Each
     * card carries {@code canPick} reflecting the employee's remaining capacity.
     */
    public List<Map<String, Object>> getAvailablePool(User employee) {
        if (!employeePickEnabled && !isAdminUser(employee)) return new ArrayList<>(); // nothing to pick
        // Workflow tasks wait in the pool as AVAILABLE; project / order / installation work is created
        // PENDING (or follows its order to IN_PROGRESS) — offer those too while nobody holds them.
        List<Task> candidates = new ArrayList<>(taskRepository.findByStatus("AVAILABLE"));
        for (String st : List.of("PENDING", "IN_PROGRESS")) {
            taskRepository.findByStatus(st).stream().filter(this::isWorkTask).forEach(candidates::add);
        }
        boolean clockedIn = isAdminUser(employee) || employeeTimeService.isClockedIn(employee);
        TodoFilter todo = new TodoFilter();
        Set<Long> myProjects = projectIdsOnTeam(employee);
        // Tasks someone has already picked stay on the board so everyone sees the whole picture; their card
        // names who took them. Shared (multi-person / team) tasks can still be joined; single-person ones
        // are shown for information only (canPick = false).
        Set<Long> seen = candidates.stream().map(Task::getId).collect(Collectors.toCollection(HashSet::new));
        for (String st : List.of("ACCEPTED", "IN_PROGRESS", "PENDING")) {
            for (Task t : taskRepository.findByStatus(st)) {
                if (seen.add(t.getId())) candidates.add(t);
            }
        }
        return candidates.stream()
                .filter(t -> !Boolean.TRUE.equals(t.getIsDeleted()))
                .filter(todo::shows)
                .filter(t -> !todo.parked(t))
                .filter(t -> isUnassigned(t) || !isOnTask(t, employee))
                .filter(t -> taskEligibilityService.isEligible(employee, t)
                        || (t.getProject() != null && myProjects.contains(t.getProject().getId())))
                .sorted(Comparator.comparing(Task::getDueDate, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(t -> {
                    Map<String, Object> card = toCard(t, employee.getId());
                    boolean held = !isUnassigned(t);
                    card.put("canPick", clockedIn && (!held || isCollaborative(t)));
                    if (held) card.put("pickedBy", card.get("assignedEmployees"));
                    return card;
                })
                .collect(Collectors.collectingAndThen(Collectors.toList(), this::attachLeadStages));
    }

    private static boolean isCollaborative(Task t) {
        return "MULTIPLE_EMPLOYEES".equals(t.getAssignmentType()) || "TEAM".equals(t.getAssignmentType());
    }

    /** Does this employee already hold a live (not cancelled / rejected) assignment on the task? */
    private boolean isOnTask(Task t, User employee) {
        return assignmentRepository.findByTaskId(t.getId()).stream()
                .anyMatch(a -> a.getEmployee() != null && employee.getId().equals(a.getEmployee().getId())
                        && !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()));
    }

    /**
     * Projects the employee works on: they hold (or held) a task there, or they're its Project Manager /
     * Assistant Manager. Project team members may take ANY open task on their project — the role gate
     * only applies to people outside it.
     */
    private Set<Long> projectIdsOnTeam(User employee) {
        Set<Long> ids = new HashSet<>();
        for (TaskAssignment a : assignmentRepository.findByEmployeeId(employee.getId())) {
            if (a.getTask() == null || a.getTask().getProject() == null) continue;
            if ("CANCELLED".equals(a.getStatus()) || "REJECTED".equals(a.getStatus())) continue;
            ids.add(a.getTask().getProject().getId());
        }
        ids.addAll(projectRepository.findIdsByManager(employee.getId()));
        return ids;
    }

    /** May this employee take the task? Eligible by role/skill, or on the task's project team. */
    private boolean canTake(User employee, Task t) {
        return canTake(employee, t, () -> projectIdsOnTeam(employee));
    }

    /** Same check, but the team lookup is supplied (and should be memoised) so a loop over many tasks runs it once. */
    private boolean canTake(User employee, Task t, java.util.function.Supplier<Set<Long>> teamIds) {
        return taskEligibilityService.isEligible(employee, t)
                || (t.getProject() != null && teamIds.get().contains(t.getProject().getId()));
    }

    private static <T> java.util.function.Supplier<T> memo(java.util.function.Supplier<T> s) {
        Object[] box = new Object[1];
        boolean[] done = new boolean[1];
        return () -> {
            if (!done[0]) { box[0] = s.get(); done[0] = true; }
            @SuppressWarnings("unchecked") T v = (T) box[0];
            return v;
        };
    }

    /** Project, order or installation work (not a lead / call task) — what the Projects & Orders tabs show. */
    private boolean isWorkTask(Task t) {
        String source = t.getSource() == null ? "" : t.getSource().toUpperCase();
        return t.getLeadId() == null
                && (t.getProject() != null || t.getInvoiceId() != null
                    || "BUNDLE".equals(source) || "SERVICE_REQUEST".equals(source));
    }

    /**
     * Puts the project's leadership pair (Project Manager + Assistant Manager) on the project's shared
     * "Execution & Installation" task, so it shows in their portal under Projects. Idempotent: anyone
     * who already has a row on the task (active or removed earlier) is left as is.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void assignProjectTeamToExecution(Long projectId) {
        if (projectId == null) return;
        List<Task> open = taskRepository.findByProjectId(projectId).stream()
                .filter(t -> !Boolean.TRUE.equals(t.getIsDeleted()) && t.getTaskTemplate() != null)
                .filter(t -> !"COMPLETED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus()))
                .toList();
        // Older projects (separate main tasks, no shared Execution task) use their Installation task.
        Task exec = open.stream().filter(t -> "TT_PM_EXECUTION".equals(t.getTaskTemplate().getCode())).findFirst()
                .or(() -> open.stream().filter(t -> "TT_PM_INSTALLATION".equals(t.getTaskTemplate().getCode())).findFirst())
                .orElse(null);
        if (exec == null || exec.getProject() == null) return;
        Project project = exec.getProject();
        List<User> team = new ArrayList<>();
        if (project.getProjectManager() != null) team.add(project.getProjectManager());
        if (project.getAssistantManager() != null) team.add(project.getAssistantManager());
        // …and whoever worked the lead (requirement, visit & quote): once the lead is a project their lead
        // tasks close, so the project's Execution task is what they carry on with in the To-Do.
        if (project.getLead() != null) {
            java.util.Set<Long> seen = team.stream().map(User::getId).collect(Collectors.toCollection(HashSet::new));
            taskRepository.findByLeadId(project.getLead().getId()).stream()
                    .filter(t -> t.getProject() == null && !Boolean.TRUE.equals(t.getIsDeleted()))
                    .sorted(Comparator.comparing(Task::getId))
                    .flatMap(t -> assignmentRepository.findByTaskId(t.getId()).stream())
                    .filter(a -> a.getEmployee() != null
                            && !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()))
                    .map(TaskAssignment::getEmployee)
                    .filter(u -> seen.add(u.getId()))
                    .forEach(team::add);
            // The employee who sent the customer's advance / conversion request, and the lead's sales
            // executive — even when their lead-task row was released or reassigned along the way.
            conversionRequestRepository.findFirstByLeadIdAndIsDeletedFalseOrderByIdDesc(project.getLead().getId())
                    .map(com.arudra.crm.entity.ProjectConversionRequest::getRequestedById)
                    .flatMap(userRepository::findById)
                    .filter(u -> seen.add(u.getId()))
                    .ifPresent(team::add);
            User sales = project.getLead().getAssignedSalesExecutive();
            if (sales != null && seen.add(sales.getId())) team.add(sales);
        }
        if (team.isEmpty()) return;
        List<AssignResourceRequest> add = team.stream()
                .filter(u -> assignmentRepository.findByTaskIdAndResourceTypeAndResourceId(
                        exec.getId(), ResourceType.EMPLOYEE, u.getId()).isEmpty())
                .map(u -> new AssignResourceRequest(ResourceType.EMPLOYEE, u.getId(),
                        u == project.getProjectManager() ? "Owner" : "Member"))
                .toList();
        if (!add.isEmpty()) assignResources(exec.getId(), add, team.get(0));
    }

    public Map<String, Object> getTaskDetail(Long taskId, User employee) {
        Task task = getTask(taskId);
        Map<String, Object> detail = toCard(task, employee != null ? employee.getId() : null);

        detail.put("description", task.getDescription());
        detail.put("assignmentType", task.getAssignmentType());
        detail.put("completionRule", task.getCompletionRule());
        // Lead-workflow tasks may carry a structured completion form (Contact/Requirement/Qualify/…),
        // or be module-driven (Measurement/BOQ) — done in a dedicated module, not by the generic button.
        String templateCode = task.getTaskTemplate() != null ? task.getTaskTemplate().getCode() : null;
        // An open call task (no lead yet) carries the Collect Requirement form — submitting it creates the lead.
        detail.put("formType", LeadTaskFormService.isOpenCallTask(task) ? "REQUIREMENT"
                : com.arudra.crm.util.LeadTaskForms.formTypeFor(templateCode));
        detail.put("leadId", task.getLeadId());
        boolean moduleDriven = com.arudra.crm.util.LeadTaskForms.isModuleDriven(templateCode);
        detail.put("moduleDriven", moduleDriven);
        detail.put("moduleLink", moduleDriven
                ? com.arudra.crm.util.LeadTaskForms.moduleLink(templateCode, task.getLeadId()) : null);
        detail.put("moduleLabel", moduleDriven
                ? com.arudra.crm.util.LeadTaskForms.moduleLabel(templateCode) : null);
        // Original lead picture — so a field employee working a lead task (Collect Requirement, Follow-up,
        // Site Visit…) can see who the customer is and what they asked for at capture, without opening the
        // edit form. Read-only, primitives-only map (no entity refs → no lazy/cyclic serialization).
        if (task.getLeadId() != null) {
            leadRepository.findById(task.getLeadId())
                    .ifPresent(lead -> detail.put("lead", toLeadInfo(lead)));
        }
        // The one shared "Project Execution" task: strip to progress + checklist + log + messages, and
        // carry the full project picture (customer, lead, BOQ items/sizes/locations, materials,
        // measurements) so the whole team has the context on the task itself.
        boolean projectExecution = ProjectService.EXECUTION_TEMPLATE_CODE.equals(templateCode);
        boolean projectInstallation = ProjectWorkService.INSTALLATION_TEMPLATE_CODE.equals(templateCode);
        detail.put("projectExecution", projectExecution);
        detail.put("projectInstallation", projectInstallation);
        // Category → Product tracking (work lines + installation checklists) lives at /api/project-work.
        detail.put("workTracking", (projectExecution || projectInstallation) && task.getProject() != null
                && projectWorkService.hasWorkLines(task.getProject().getId()));
        detail.put("projectId", task.getProject() != null ? task.getProject().getId() : null);
        detail.put("closingTask", projectWorkService.isClosingTask(task));
        // A bill's installation task that installs stitched orders: their status + what is still owed.
        Map<String, Object> installOrder = bundleService.installInfo(task.getId());
        detail.put("installOrder", installOrder);
        // Installer's on-site steps (seeded once; ticked like any checklist).
        if (installOrder != null) taskChecklistService.seedNamedChecklist(task, INSTALL_STEPS_CHECKLIST, INSTALL_STEPS);
        // A stitching / making order's board task: the order itself (items, specs, steps, history).
        detail.put("order", "BUNDLE".equals(task.getSource()) ? bundleService.orderForTask(task.getId()) : null);
        detail.put("viewerId", employee != null ? employee.getId() : null); // lets the chat tell "my" messages apart
        if ((projectExecution || projectInstallation) && task.getProject() != null) {
            if (!detail.containsKey("lead") && task.getProject().getLead() != null) {
                detail.put("lead", toLeadInfo(task.getProject().getLead()));
            }
            detail.put("projectInfo", projectService.getExecutionContext(task.getProject().getId()));
        }
        detail.put("customer", task.getProject() != null && task.getProject().getCustomer() != null
                ? task.getProject().getCustomer().getName() : null);
        // Site navigation: a human-readable address for display, plus a ready-to-open maps URL that
        // prefers the most precise locator available (saved map link → GPS coords → address text), so
        // the "Navigate to site" button reliably takes a field employee to the right place.
        detail.put("location", siteAddressText(task.getProject()));
        detail.put("mapUrl", siteMapUrl(task.getProject()));
        // Who to meet and how to reach them, for every kind of task (project, field work, service,
        // walk-in install…) — the lead card covers lead-linked tasks in more depth.
        detail.put("contact", toContactInfo(task));
        detail.put("floor", task.getRoom() != null ? task.getRoom().getFloorName() : null);
        detail.put("estimatedHours", task.getEstimatedHours());
        detail.put("actualHours", task.getActualHours());
        detail.put("startDate", task.getStartDate());
        detail.put("dueDate", task.getDueDate());
        detail.put("completedDate", task.getCompletedDate());

        putJoinInfo(detail, task, employee);
        detail.put("cancelRequest", taskCancelRequestService.pendingForTask(taskId));
        detail.put("team", assignmentRepository.findByTaskId(taskId).stream().map(this::toAssignmentSummary).collect(Collectors.toList()));
        detail.put("checklist", checklistRepository.findByTaskId(taskId).stream().map(this::toChecklistSummary).collect(Collectors.toList()));
        detail.put("mentionable", mentionService.mentionable(task).stream()
                .map(u -> Map.of("userId", u.getId(), "name", u.getName())).collect(Collectors.toList()));
        detail.put("comments", commentRepository.findByTaskIdOrderByCreatedAtDesc(taskId).stream()
                .map(this::toCommentSummary).collect(Collectors.toList()));
        // Closed by the office on the employee's behalf → the portal shows a read-only banner.
        commentRepository.findByTaskIdOrderByCreatedAtDesc(taskId).stream()
                .filter(c -> OFFICE_CLOSE_ROLE.equals(c.getRole()))
                .findFirst()
                .ifPresent(c -> {
                    Map<String, Object> office = new HashMap<>();
                    office.put("by", c.getAuthor() != null ? c.getAuthor().getName() : null);
                    office.put("at", c.getCreatedAt());
                    office.put("note", c.getContent());
                    detail.put("closedByOffice", office);
                });
        detail.put("attachments", attachmentRepository.findByTaskId(taskId).stream()
                .map(a -> Map.of("id", a.getId(), "fileName", a.getFileName(), "fileUrl", a.getFileUrl()))
                .collect(Collectors.toList()));
        detail.put("progress", progressUpdateRepository.findByTaskIdOrderByCreatedAtDesc(taskId).stream()
                .map(this::toProgressSummary).collect(Collectors.toList()));
        detail.put("issues", issueRepository.findByTaskIdOrderByReportedAtDesc(taskId).stream()
                .map(this::toIssueSummary).collect(Collectors.toList()));
        detail.put("materialUsage", materialUsageRepository.findByTaskIdOrderByUsedAtDesc(taskId).stream()
                .map(this::toMaterialUsageSummary).collect(Collectors.toList()));
        detail.put("checkins", checkInRepository.findByTaskIdOrderByCheckInTimeDesc(taskId).stream()
                .map(this::toCheckInSummary).collect(Collectors.toList()));
        return detail;
    }

    /**
     * Compact, read-only snapshot of the lead as captured — the same picture the office sees on the
     * lead's Overview, flattened to primitives so the mobile task page can show it without any extra
     * request. Ordered by how a field employee reads it: who, how to reach them, what they want, the
     * property, budget/timeline, and how the lead came in.
     */
    private Map<String, Object> toLeadInfo(com.arudra.crm.entity.Lead l) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        // Who
        m.put("id", l.getId());
        m.put("leadNumber", l.getLeadNumber());
        m.put("requirementPercent", l.getRequirementPercent());
        m.put("name", l.getName());
        m.put("companyName", l.getCompanyName());
        m.put("contactPerson", l.getContactPerson());
        m.put("leadType", l.getLeadType());
        m.put("leadSource", l.getLeadSource());
        m.put("priority", l.getPriority());
        m.put("status", l.getStatus());
        m.put("stage", l.getStage());
        m.put("leadTemperature", l.getLeadTemperature());
        m.put("rating", l.getRating());
        // How to reach them
        m.put("mobileNumber", l.getMobileNumber());
        m.put("alternateMobile", l.getAlternateMobile());
        m.put("whatsappNumber", l.getWhatsappNumber());
        m.put("email", l.getEmail());
        m.put("gstNumber", l.getGstNumber());
        // Where
        m.put("address", l.getAddress());
        m.put("city", l.getCity());
        m.put("district", l.getDistrict());
        m.put("state", l.getState());
        m.put("pincode", l.getPincode());
        m.put("landmark", l.getLandmark());
        m.put("googleMapLocation", l.getGoogleMapLocation());
        // Property
        m.put("propertyType", l.getPropertyType());
        m.put("propertyName", l.getPropertyName());
        m.put("siteAddress", l.getSiteAddress());
        m.put("currentConstructionStage", l.getCurrentConstructionStage());
        m.put("floorCount", l.getFloorCount());
        m.put("areaSqft", l.getAreaSqft());
        m.put("expectedWorkArea", l.getExpectedWorkArea());
        // What they want
        m.put("requirementCategory", l.getRequirementCategory());
        m.put("requirementProduct", l.getRequirementProduct());
        m.put("projectDescription", l.getProjectDescription());
        m.put("customerRequirements", l.getCustomerRequirements());
        m.put("roomsRequired", l.getRoomsRequired());
        m.put("specialRequests", l.getSpecialRequests());
        m.put("preferredDesignStyle", l.getPreferredDesignStyle());
        m.put("preferredMaterial", l.getPreferredMaterial());
        m.put("preferredColorTheme", l.getPreferredColorTheme());
        m.put("estimatedDuration", l.getEstimatedDuration());
        m.put("preferredCompletionDate", l.getPreferredCompletionDate());
        // Scope checklist → the enabled labels only (what to build)
        List<String> scope = new java.util.ArrayList<>();
        if (Boolean.TRUE.equals(l.getReqKitchen())) scope.add("Modular Kitchen");
        if (Boolean.TRUE.equals(l.getReqWardrobe())) scope.add("Wardrobe");
        if (Boolean.TRUE.equals(l.getReqTvUnit())) scope.add("TV Unit");
        if (Boolean.TRUE.equals(l.getReqFalseCeiling())) scope.add("False Ceiling");
        if (Boolean.TRUE.equals(l.getReqPainting())) scope.add("Painting");
        if (Boolean.TRUE.equals(l.getReqFlooring())) scope.add("Flooring");
        if (Boolean.TRUE.equals(l.getReqElectrical())) scope.add("Electrical");
        if (Boolean.TRUE.equals(l.getReqPlumbing())) scope.add("Plumbing");
        if (Boolean.TRUE.equals(l.getReqWoodFinish())) scope.add("Wood Finish");
        m.put("scope", scope);
        // Budget & timeline
        m.put("estimatedBudget", l.getEstimatedBudget());
        m.put("minimumBudget", l.getMinimumBudget());
        m.put("maximumBudget", l.getMaximumBudget());
        m.put("expectedProjectValue", l.getExpectedProjectValue());
        m.put("paymentPreference", l.getPaymentPreference());
        m.put("expectedStartDate", l.getExpectedStartDate());
        m.put("expectedEndDate", l.getExpectedEndDate());
        // Follow-up context
        m.put("nextFollowUpDate", l.getNextFollowUpDate());
        m.put("nextFollowUpTime", l.getNextFollowUpTime());
        m.put("followUpNotes", l.getFollowUpNotes());
        m.put("siteVisitDate", l.getSiteVisitDate());
        // How the lead came in
        m.put("referralType", l.getReferralType());
        m.put("referrerName", l.getReferrerName());
        m.put("referrerContact", l.getReferrerContact());
        m.put("referralNotes", l.getReferralNotes());
        m.put("remarks", l.getRemarks());
        // Who brought the lead in and who handles it.
        m.put("leadOwnerName", userName(l.getLeadOwner()));
        m.put("leadManagerName", l.getLeadManagers().stream().map(User::getName).collect(java.util.stream.Collectors.joining(", ")));
        m.put("salesExecutiveName", userName(l.getAssignedSalesExecutive()));
        m.put("referredByEmployeeName", userName(l.getReferredByEmployee()));
        m.put("capturedByName", auditorName(l.getCreatedBy()));
        m.put("capturedAt", l.getCreatedAt());
        // Media captured with the lead — the photos and voice notes the office/employee attached at
        // capture. Each classified into a coarse kind so the app can render a thumbnail, an audio
        // player, a video, or a file link.
        m.put("media", leadDocumentRepository.findByLeadId(l.getId()).stream()
                .filter(d -> isNotBlank(d.getFileUrl()))
                .map(d -> {
                    Map<String, Object> md = new java.util.LinkedHashMap<>();
                    md.put("fileName", d.getFileName());
                    md.put("fileUrl", d.getFileUrl());
                    md.put("category", d.getCategory());
                    md.put("kind", mediaKind(d));
                    return md;
                })
                .collect(Collectors.toList()));
        return m;
    }

    /** Coarse media kind (IMAGE / AUDIO / VIDEO / FILE) from the document type, category, or file extension. */
    private String mediaKind(com.arudra.crm.entity.LeadDocument d) {
        String type = (d.getDocumentType() == null ? "" : d.getDocumentType()).toLowerCase();
        String cat = (d.getCategory() == null ? "" : d.getCategory()).toLowerCase();
        String url = (d.getFileUrl() == null ? "" : d.getFileUrl()).toLowerCase();
        if (type.contains("image") || cat.contains("photo") || cat.contains("image")
                || url.matches(".*\\.(jpg|jpeg|png|gif|webp|bmp|heic)(\\?.*)?$")) return "IMAGE";
        if (type.contains("audio") || cat.contains("voice") || cat.contains("audio")
                || url.matches(".*\\.(mp3|wav|m4a|aac|ogg|webm|opus)(\\?.*)?$")) return "AUDIO";
        if (type.contains("video") || cat.contains("video")
                || url.matches(".*\\.(mp4|mov|avi|mkv|webm)(\\?.*)?$")) return "VIDEO";
        return "FILE";
    }

    /** Best human-readable site address for a project: property address, else the customer's site/billing address + city. */
    private String siteAddressText(com.arudra.crm.entity.Project project) {
        if (project == null) return null;
        if (isNotBlank(project.getPropertyAddress())) return project.getPropertyAddress().trim();
        com.arudra.crm.entity.Customer c = project.getCustomer();
        if (c == null) return null;
        String base = isNotBlank(c.getSiteAddress()) ? c.getSiteAddress()
                : (isNotBlank(c.getBillingAddress()) ? c.getBillingAddress() : null);
        String tail = java.util.stream.Stream.of(c.getCity(), c.getPincode())
                .filter(this::isNotBlank).collect(Collectors.joining(", "));
        if (isNotBlank(base) && isNotBlank(tail)) return base.trim() + ", " + tail;
        if (isNotBlank(base)) return base.trim();
        return isNotBlank(tail) ? tail : null;
    }

    /**
     * A ready-to-open maps/navigation URL for the project site, most-precise-first:
     *   1. the customer's saved Google Maps link (used as-is when it's a real URL),
     *   2. the customer's stored GPS coordinates,
     *   3. the best address text we can assemble.
     * Returns null only when there is nothing at all to navigate to.
     */
    private String siteMapUrl(com.arudra.crm.entity.Project project) {
        if (project == null) return null;
        com.arudra.crm.entity.Customer c = project.getCustomer();
        if (c != null) {
            String saved = c.getGoogleMapLocation();
            if (isNotBlank(saved)) {
                String s = saved.trim();
                if (s.startsWith("http://") || s.startsWith("https://")) return s;
                return mapsQuery(s);
            }
            if (c.getLatitude() != null && c.getLongitude() != null) {
                return mapsQuery(c.getLatitude() + "," + c.getLongitude());
            }
        }
        String address = siteAddressText(project);
        return isNotBlank(address) ? mapsQuery(address) : null;
    }

    /**
     * The customer behind a task — from its project, its own customer link, or the walk-in invoice — with
     * phone, address and a maps link, plus the project's sales executive (who got the job). Null when the
     * task isn't tied to a customer.
     */
    private Map<String, Object> toContactInfo(Task task) {
        com.arudra.crm.entity.Project project = task.getProject();
        com.arudra.crm.entity.Customer c = project != null ? project.getCustomer() : null;
        if (c == null && task.getCustomerId() != null) c = customerRepository.findById(task.getCustomerId()).orElse(null);
        if (c == null && task.getInvoiceId() != null) {
            c = invoiceRepository.findById(task.getInvoiceId()).map(i -> i.getCustomer()).orElse(null);
        }
        if (c == null) return null;
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("customerId", c.getId());
        m.put("name", c.getName());
        m.put("phone", c.getPhone());
        m.put("alternatePhone", c.getAlternatePhone());
        m.put("whatsappNumber", c.getWhatsappNumber());
        m.put("email", c.getEmail());
        String address = project != null ? siteAddressText(project)
                : (isNotBlank(c.getSiteAddress()) ? c.getSiteAddress() : c.getBillingAddress());
        m.put("address", address);
        m.put("city", c.getCity());
        m.put("pincode", c.getPincode());
        String map = project != null ? siteMapUrl(project) : null;
        if (map == null && isNotBlank(c.getGoogleMapLocation())) {
            String g = c.getGoogleMapLocation().trim();
            map = g.startsWith("http://") || g.startsWith("https://") ? g : mapsQuery(g);
        }
        if (map == null && isNotBlank(address)) map = mapsQuery(address + (isNotBlank(c.getCity()) ? ", " + c.getCity() : ""));
        m.put("mapUrl", map);
        m.put("salesExecutiveName", project != null ? userName(project.getSalesExecutive()) : null);
        m.put("projectManagerName", project != null ? userName(project.getProjectManager()) : null);
        return m;
    }

    private String userName(User u) {
        return u != null ? u.getName() : null;
    }

    /** created_by holds the login (email) — show the person's name when we can find them. */
    private String auditorName(String login) {
        if (!isNotBlank(login) || "system".equalsIgnoreCase(login)) return null;
        return userRepository.findByEmail(login).map(User::getName).orElse(login);
    }

    private String mapsQuery(String query) {
        return "https://www.google.com/maps/search/?api=1&query="
                + java.net.URLEncoder.encode(query, java.nio.charset.StandardCharsets.UTF_8);
    }

    private boolean isNotBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }

    // ---------------------------------------------------------------- Assignment (manager side)

    /** Back-compat: assign one or more employees. Delegates to the unified resource path. */
    @LogActivity(module = "EMPLOYEE_TASK", action = "ASSIGN")
    public Task assignEmployees(Long taskId, List<Long> employeeIds, String role, User assignedBy) {
        List<AssignResourceRequest> requests = employeeIds.stream()
                .map(id -> new AssignResourceRequest(ResourceType.EMPLOYEE, id, role))
                .collect(Collectors.toList());
        return assignResources(taskId, requests, assignedBy);
    }

    /**
     * Unified assignment: attach any workforce resource (employee OR contractor, extensible) to a
     * task. Employees get the legacy {@code employee} pointer set too (so the mobile module keeps
     * working); contractors don't (no login). The primary pointer is mirrored onto the Task for
     * display. Both types then flow through the exact same lifecycle/progress/completion workflow.
     */
    @LogActivity(module = "EMPLOYEE_TASK", action = "ASSIGN")
    public Task assignResources(Long taskId, List<AssignResourceRequest> resources, User assignedBy) {
        Task task = getTask(taskId);
        for (AssignResourceRequest r : resources) {
            String type = ResourceType.normalize(r.getResourceType());
            Long rid = r.getResourceId();
            if (!ResourceType.isValid(type) || rid == null || !workforceResourceService.exists(type, rid)) {
                throw new RuntimeException("Unknown workforce resource: " + type + " #" + rid);
            }
            TaskAssignment existing = assignmentRepository.findByTaskIdAndResourceTypeAndResourceId(taskId, type, rid).orElse(null);
            if (existing != null) {
                if ("CANCELLED".equals(existing.getStatus()) || "REJECTED".equals(existing.getStatus())) {
                    existing.setStatus("ASSIGNED"); // re-assigning someone who was taken off earlier
                    existing.setAssignedBy(assignedBy);
                    assignmentRepository.save(existing);
                    if (ResourceType.EMPLOYEE.equals(type) && existing.getEmployee() != null) {
                        task.setAssignedEmployee(existing.getEmployee());
                        notificationService.dispatch("Task Assigned", "You were assigned: " + task.getTaskName(),
                                "TASK", rid, "/employee/tasks/" + taskId);
                    }
                }
                continue; // already assigned
            }
            TaskAssignment assignment = new TaskAssignment();
            assignment.setTask(task);
            assignment.setResourceType(type);
            assignment.setResourceId(rid);
            assignment.setAssignedBy(assignedBy);
            assignment.setRole(r.getRole());
            assignment.setStatus("ASSIGNED");

            if (ResourceType.EMPLOYEE.equals(type)) {
                User employee = userRepository.findById(rid).orElseThrow(() -> new RuntimeException("Employee not found"));
                assignment.setEmployee(employee);
                assignmentRepository.save(assignment);
                task.setAssignedEmployee(employee); // mirror primary pointer for display/back-compat
                notificationService.dispatch("Task Assigned", "You were assigned: " + task.getTaskName(),
                        "TASK", rid, "/employee/tasks/" + taskId);
            } else if (ResourceType.CONTRACTOR.equals(type)) {
                assignmentRepository.save(assignment);
                contractorRepository.findById(rid).ifPresent(task::setContractor);
                // Contractors have no login by default — notify the project managers instead.
                String cname = workforceResourceService.displayName(type, rid);
                Long projectId = task.getProject() != null ? task.getProject().getId() : null;
                for (Long mgr : managersForTask(task)) {
                    notificationService.dispatch("Contractor Assigned",
                            cname + " was assigned: " + task.getTaskName(), "TASK", mgr,
                            projectId != null ? "/projects/" + projectId : null);
                }
            }
        }
        recomputeTaskStatus(task);
        Task saved = taskRepository.save(task);
        if (!resources.isEmpty()) {
            AssignResourceRequest last = resources.get(resources.size() - 1);
            syncBundleAssignee(saved, ResourceType.normalize(last.getResourceType()), last.getResourceId(), assignedBy);
        }
        return saved;
    }

    /**
     * A bundle's board task (source BUNDLE) was (re)assigned from the task board: mirror the tailor
     * onto the bundle so the bundle page, its filters and the sticker job card stay in step.
     */
    private void syncBundleAssignee(Task task, String type, Long rid, User by) {
        if (!"BUNDLE".equals(task.getSource())) return;
        bundleRepository.findFirstByTaskIdAndIsDeletedFalse(task.getId()).ifPresent(b -> {
            if (java.util.Objects.equals(b.getResourceType(), type) && java.util.Objects.equals(b.getResourceId(), rid)) return;
            // The order already has its main tailor: anyone added on the board joins as an extra person.
            if (b.getResourceId() != null && rid != null) return;
            b.setResourceType(type);
            b.setResourceId(rid);
            bundleRepository.save(b);
            com.arudra.crm.entity.BundleEvent e = new com.arudra.crm.entity.BundleEvent();
            e.setBundleId(b.getId());
            e.setFromStatus(b.getStatus());
            e.setToStatus(b.getStatus());
            if (by != null) {
                e.setUserId(by.getId());
                e.setUserName(by.getName());
            }
            e.setNote(rid == null ? "Unassigned on the task board"
                    : "Assigned to " + workforceResourceService.displayName(type, rid) + " on the task board");
            bundleEventRepository.save(e);
        });
    }

    /** Back-compat: remove an employee assignment by employee id. */
    public void removeAssignment(Long taskId, Long employeeId) {
        removeResourceAssignment(taskId, ResourceType.EMPLOYEE, employeeId);
    }

    /** Unified: cancel a resource's assignment on a task. */
    public void removeResourceAssignment(Long taskId, String resourceType, Long resourceId) {
        String type = ResourceType.normalize(resourceType);
        assignmentRepository.findByTaskIdAndResourceTypeAndResourceId(taskId, type, resourceId).ifPresent(a -> {
            a.setStatus("CANCELLED");
            assignmentRepository.save(a);
        });
        Task task = recomputeAndSave(getTask(taskId));
        // Removed the bundle's tailor on the board: fall back to whoever is still on the task (or nobody).
        if ("BUNDLE".equals(task.getSource())) {
            bundleRepository.findFirstByTaskIdAndIsDeletedFalse(taskId).ifPresent(b -> {
                if (!java.util.Objects.equals(b.getResourceType(), type) || !java.util.Objects.equals(b.getResourceId(), resourceId)) return;
                TaskAssignment next = assignmentRepository.findByTaskId(taskId).stream()
                        .filter(a -> !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()))
                        .reduce((x, y) -> y).orElse(null);
                syncBundleAssignee(task, next == null ? null : next.getResourceType(), next == null ? null : next.getResourceId(), null);
            });
        }
    }

    // ---------------------------------------------------------------- Lifecycle

    @LogActivity(module = "EMPLOYEE_TASK", action = "ACCEPT")
    public Task accept(Long taskId, User employee) {
        TaskAssignment a = getAssignment(taskId, employee.getId());
        a.setStatus("ACCEPTED");
        a.setAcceptedAt(LocalDateTime.now());
        assignmentRepository.save(a);
        return recomputeAndSave(a.getTask());
    }

    @LogActivity(module = "EMPLOYEE_TASK", action = "START")
    public Task start(Long taskId, User employee) {
        TaskAssignment a = getAssignment(taskId, employee.getId());
        a.setStatus("IN_PROGRESS");
        if (a.getStartedAt() == null) {
            a.setStartedAt(LocalDateTime.now());
        }
        assignmentRepository.save(a);
        return recomputeAndSave(a.getTask());
    }

    @LogActivity(module = "EMPLOYEE_TASK", action = "PAUSE")
    public Task pause(Long taskId, User employee, String remarks) {
        TaskAssignment a = getAssignment(taskId, employee.getId());
        a.setStatus("PAUSED");
        if (remarks != null) a.setRemarks(remarks);
        assignmentRepository.save(a);
        return recomputeAndSave(a.getTask());
    }

    @LogActivity(module = "EMPLOYEE_TASK", action = "RESUME")
    public Task resume(Long taskId, User employee) {
        TaskAssignment a = getAssignment(taskId, employee.getId());
        a.setStatus("IN_PROGRESS");
        assignmentRepository.save(a);
        return recomputeAndSave(a.getTask());
    }

    @Autowired
    private com.arudra.crm.repository.SiteVisitRepository siteVisitRepository;

    private static boolean filled(String s) { return s != null && !s.trim().isEmpty(); }

    /**
     * What a "Lead Works" task is still missing when the employee wants to finish it: site location, site
     * photos/documents, a recorded site visit and a quote. Empty for any other task. These are warnings,
     * not blockers — the employee may complete anyway after confirming.
     */
    public List<String> leadWorksMissing(Long taskId) {
        Task t = getTask(taskId);
        List<String> missing = new java.util.ArrayList<>();
        if (t.getTaskTemplate() == null || !LEAD_WORKS_CODE.equals(t.getTaskTemplate().getCode())
                || t.getLeadId() == null) return missing;
        Long leadId = t.getLeadId();
        com.arudra.crm.entity.Lead lead = leadRepository.findById(leadId).orElse(null);
        if (lead == null) return missing;
        if (!filled(lead.getGoogleMapLocation()) && !filled(lead.getSiteAddress())) missing.add("Site location (GPS pin or site address)");
        boolean photos = leadDocumentRepository.findByLeadId(leadId).stream()
                .anyMatch(d -> !Boolean.TRUE.equals(d.getIsDeleted()));
        if (!photos) missing.add("Site photos / documents");
        boolean visit = !siteVisitRepository.findByLeadIdAndIsDeletedFalseOrderByScheduledDateDesc(leadId).isEmpty();
        if (!visit) missing.add("Site visit notes");
        if (quotationRepository.findByLeadIdOrderByCreatedAtDesc(leadId).isEmpty()) missing.add("Quote");
        return missing;
    }

    public Task complete(Long taskId, User employee, String remarks) {
        return complete(taskId, employee, remarks, false);
    }

    @LogActivity(module = "EMPLOYEE_TASK", action = "COMPLETE")
    public Task complete(Long taskId, User employee, String remarks, boolean force) {
        assertTaskEditableBy(taskId, employee);
        // Module-driven tasks (Measurement/BOQ) can't be finished by hand — they close automatically
        // when the real work is finalized in their module. Manual completion would falsely advance the
        // workflow (e.g. generate the BOQ task with no measurement recorded).
        Task guard = getTask(taskId);
        // A call follow-up closes through its outcome (lead created / added to a lead / not a lead).
        if ("CALL_RECORDING".equals(guard.getSource())) {
            throw new IllegalStateException("Finish this call from its Lead section — create the lead, add the call "
                    + "to an existing lead, or mark it Not a lead.");
        }
        // Installing stitched orders closes through Mark Installed (it hands the orders over too).
        if (bundleService.installPending(taskId)) {
            throw new IllegalStateException("Use Mark Installed once the order is installed — it closes this task "
                    + "and hands the order over.");
        }
        boolean leadWorks = guard.getTaskTemplate() != null && LEAD_WORKS_CODE.equals(guard.getTaskTemplate().getCode());
        // Lead Works can be completed by hand, but only after the employee confirms any missing details.
        if (leadWorks && !force) {
            List<String> missing = leadWorksMissing(taskId);
            if (!missing.isEmpty()) {
                throw new IllegalStateException("Still missing: " + String.join(", ", missing)
                        + ". Confirm to complete the task anyway.");
            }
        }
        if (!leadWorks && guard.getTaskTemplate() != null
                && com.arudra.crm.util.LeadTaskForms.isModuleDriven(guard.getTaskTemplate().getCode())) {
            throw new IllegalStateException("This task is completed automatically when its work is finalized "
                    + "in its dedicated module — it can't be marked done here.");
        }
        // The shared project tasks close only when their work is done: product-tracked projects need
        // every product at site (Execution) / every category installed (Installation); older projects
        // need every BOQ work item ticked.
        Long guardProjectId = guard.getProject() != null ? guard.getProject().getId() : null;
        boolean tracked = projectWorkService.hasWorkLines(guardProjectId);
        if (ProjectWorkService.isExecutionTask(guard)) {
            boolean combined = projectWorkService.isCombined(guardProjectId);
            if (tracked && combined && projectWorkService.overallPercent(guardProjectId) < 100) {
                throw new IllegalStateException("Get every product to site and every category's installation to 100% before submitting Execution & Installation.");
            }
            if (tracked && !combined && projectWorkService.executionPercent(guardProjectId) < 100) {
                throw new IllegalStateException("Finish every product's steps (material, making, delivery to site) before completing the project execution.");
            }
            if (!tracked && !checklistItemsAllDone(taskId)) {
                throw new IllegalStateException("Tick off every work item in the checklist before completing the project execution.");
            }
        }
        if (ProjectWorkService.isInstallationTask(guard) && tracked
                && projectWorkService.installationPercent(guardProjectId) < 100) {
            throw new IllegalStateException("Every category's installation must reach 100% before completing the installation.");
        }
        TaskAssignment a = getAssignment(taskId, employee.getId());
        a.setStatus("COMPLETED");
        a.setCompletedAt(LocalDateTime.now());
        if (remarks != null) a.setRemarks(remarks);
        assignmentRepository.save(a);
        Task task = a.getTask();

        // Honor the task's completion rule (defaults to OWNER_APPROVAL for anything unset):
        //   ANY_PARTICIPANT   → the task is done the moment one participant finishes.
        //   ALL_PARTICIPANTS  → done once every active participant has finished (no manager step).
        //   OWNER_APPROVAL    → participants submit; owner/manager approves via approveCompletion.
        String rule = task.getCompletionRule() == null ? "OWNER_APPROVAL" : task.getCompletionRule();
        boolean finalizeNow = "ANY_PARTICIPANT".equals(rule)
                || ("ALL_PARTICIPANTS".equals(rule) && allActiveAssignmentsCompleted(task));
        if (finalizeNow) {
            return finalizeTaskCompletion(task, employee);
        }

        // Not final yet — notify delivery trackers that this participant submitted their part.
        String title = "Task Completed";
        String message = employee.getName() + " completed \"" + task.getTaskName() + "\"";
        for (Long mgr : managersForTask(task)) {
            notificationService.dispatch(title, message, "TASK", mgr, "/tasks");
        }
        notificationService.dispatchToAdmins(title, message, "TASK", "/tasks", employee.getId());

        Task result = recomputeAndSave(task); // → WAITING_APPROVAL once all participants are done
        // Execution task now fully submitted → park the project at 99% until an admin signs off.
        if ("WAITING_APPROVAL".equals(result.getStatus())) markProjectPendingApproval(result);
        return result;
    }

    /**
     * Collect Requirement submitted from the lead workspace: close it as COMPLETED right away (no manager
     * approval step) so the next task — Site Visit, Measure & Quote — is created in the same request and
     * the employee carries on in the same page. The captured data is applied to the lead on finalize.
     */
    @Transactional
    @LogActivity(module = "EMPLOYEE_TASK", action = "COMPLETE")
    public Task completeLeadRequirement(Long taskId, User employee, String remarks) {
        assertTaskEditableBy(taskId, employee);
        TaskAssignment a = getAssignment(taskId, employee.getId());
        a.setStatus("COMPLETED");
        a.setCompletedAt(LocalDateTime.now());
        if (remarks != null) a.setRemarks(remarks);
        assignmentRepository.save(a);
        return finalizeTaskCompletion(a.getTask(), employee);
    }

    /**
     * Force-close a lead data-entry task as COMPLETED (skipping the OWNER_APPROVAL "waiting" step) —
     * used when a follow-up attempt is recorded and immediately superseded by a freshly spawned task.
     * Without this the superseded attempt would sit in WAITING_APPROVAL and, being un-approved, block
     * the phase from ever advancing once the real requirement is finally captured.
     */
    @Transactional
    public Task finalizeLeadAttempt(Long taskId, User employee) {
        return finalizeTaskCompletion(getTask(taskId), employee);
    }

    /** Finalize a task as COMPLETED, close its assignments, notify, and drive the workflow forward. */
    /** Closes a bill's installation task once every order it installs is delivered (BundleService). */
    @Transactional
    public void finishInstallTask(Long taskId, User by) {
        Task task = taskRepository.findById(taskId).orElse(null);
        if (task == null || "COMPLETED".equals(task.getStatus()) || "CANCELLED".equals(task.getStatus())) return;
        if (by == null) {
            taskLifecycle.close(task);
            return;
        }
        finalizeTaskCompletion(task, by);
    }

    /** Comment role marking a task the office completed on the employee's behalf ("By office" badge). */
    public static final String OFFICE_CLOSE_ROLE = "OFFICE_CLOSE";
    public static final String COLLECT_REQUIREMENT_CODE = "TT_COLLECT_REQUIREMENT";
    /** "Lead Works" — the one lead task (site visit, measure & quote); template code kept from the merged task. */
    public static final String LEAD_WORKS_CODE = "TT_MEASURE_QUOTE";

    @Autowired @org.springframework.context.annotation.Lazy
    private TaskTimeService taskTimeService;

    @Autowired
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    /**
     * The office did a lead's requirement work itself (edited the requirement, booked a visit, saved a
     * measurement or created a quote) → close the lead's open "Collect Requirement" task(s) as done by
     * the office, so the workflow generates "Site Visit, Measure & Quote". That next task goes to the
     * employee who held Collect Requirement, who is told what happened. Skipped when the person doing the
     * work is the task's own assignee — that is the employee finishing their own task the normal way.
     */
    // Runs AFTER the office's own save commits, in its own transaction — a problem here can never roll
    // back the lead / visit / measurement / quote the office just saved.
    @org.springframework.transaction.event.TransactionalEventListener(fallbackExecution = true)
    public void onLeadRequirementCollected(com.arudra.crm.event.LeadRequirementCollectedEvent event) {
        if (event.getLeadId() == null) return;
        try {
            org.springframework.transaction.support.TransactionTemplate tx =
                    new org.springframework.transaction.support.TransactionTemplate(transactionManager);
            tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            // 1) close Collect Requirement (own transaction)…
            Object[] handover = tx.execute(status -> closeRequirementByOffice(event));
            // 2) …then hand the next task to the same employee(s), separately, so an assignment problem
            //    (e.g. capacity) can never undo the close.
            if (handover != null) {
                Long nextId = (Long) handover[0];
                @SuppressWarnings("unchecked") List<Long> holderIds = (List<Long>) handover[1];
                Long byId = (Long) handover[2];
                try {
                    tx.executeWithoutResult(status -> {
                        User assignedBy = userRepository.findById(byId).orElse(null);
                        assignResources(nextId, holderIds.stream()
                                .map(id -> new AssignResourceRequest(com.arudra.crm.entity.ResourceType.EMPLOYEE, id, null))
                                .toList(), assignedBy);
                    });
                } catch (Exception e) {
                    org.slf4j.LoggerFactory.getLogger(EmployeeTaskService.class)
                            .warn("Next lead task {} not assigned after office close: {}", nextId, e.getMessage());
                }
            }
        } catch (Exception e) {
            // Never let the office's own save fail because of task housekeeping.
            org.slf4j.LoggerFactory.getLogger(EmployeeTaskService.class)
                    .warn("Collect Requirement close failed for lead {}: {}", event.getLeadId(), e.getMessage());
        }
    }

    /** @return {nextTaskId, holderEmployeeIds, assignedById} when the next task should be handed over, else null. */
    private Object[] closeRequirementByOffice(com.arudra.crm.event.LeadRequirementCollectedEvent event) {
        List<Task> open = taskRepository.findByLeadId(event.getLeadId()).stream()
                .filter(t -> !Boolean.TRUE.equals(t.getIsDeleted()))
                // Converted lead → every lead-workflow task (any template, old versions and follow-ups
                // included); otherwise just Collect Requirement.
                .filter(t -> t.getTaskTemplate() != null && t.getProject() == null
                        && (event.isLeadConverted() || COLLECT_REQUIREMENT_CODE.equals(t.getTaskTemplate().getCode())))
                .filter(t -> !"COMPLETED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus()))
                .sorted(Comparator.comparing(Task::getId))
                .toList();
        if (open.isEmpty()) return null;

        User by = event.getByUserId() != null ? userRepository.findById(event.getByUserId()).orElse(null) : null;
        // Who was working the requirement (live assignments) — they inherit the next task.
        java.util.LinkedHashMap<Long, User> holders = new java.util.LinkedHashMap<>();
        for (Task t : open) {
            for (TaskAssignment a : assignmentRepository.findByTaskId(t.getId())) {
                if (a.getEmployee() != null && !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus())) {
                    holders.putIfAbsent(a.getEmployee().getId(), a.getEmployee());
                }
            }
        }
        if (!event.isLeadConverted() && by != null && holders.containsKey(by.getId())) return null; // the assignee's own work

        String who = by != null ? by.getName() : "the office";
        // A note needs an author — for system/backfill closes, credit the first admin account.
        User author = by != null ? by : userRepository.findAll().stream()
                .filter(u -> u.getRoles() != null && u.getRoles().stream().anyMatch(r -> "ROLE_ADMIN".equals(r.getName())))
                .min(Comparator.comparing(User::getId)).orElse(null);
        for (Task t : open) {
            for (User h : holders.values()) {
                taskTimeService.stopIfRunning(t.getId(), h);
            }
            if (author != null) {
                TaskComment note = new TaskComment();
                note.setTask(t);
                note.setAuthor(author);
                note.setRole(OFFICE_CLOSE_ROLE);
                note.setContent("Completed by " + who + " (office) — " + event.getReason() + ".");
                commentRepository.save(note);
            }
            finalizeTaskCompletion(t, by);
        }

        if (event.isLeadConverted()) {
            if (event.isNotify()) {
                String customer = leadRepository.findById(event.getLeadId())
                        .map(com.arudra.crm.entity.Lead::getName).orElse("the lead");
                for (User h : holders.values()) {
                    notificationService.dispatch("Lead moved to project",
                            customer + " is now a project — your lead task was closed by the office.",
                            "TASK", h.getId(), "/employee/tasks");
                }
            }
            return null;
        }

        // The workflow has generated the next task — hand it to whoever held the requirement task.
        Task next = taskRepository.findByLeadId(event.getLeadId()).stream()
                .filter(t -> !Boolean.TRUE.equals(t.getIsDeleted()))
                .filter(t -> t.getTaskTemplate() != null && !COLLECT_REQUIREMENT_CODE.equals(t.getTaskTemplate().getCode()))
                .filter(t -> !"COMPLETED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus()))
                .max(Comparator.comparing(Task::getId))
                .orElse(null);
        boolean nextUnassigned = next != null && assignmentRepository.findByTaskId(next.getId()).stream()
                .noneMatch(a -> !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()));
        if (event.isNotify()) {
            String customer = open.get(0).getLeadId() != null
                    ? leadRepository.findById(open.get(0).getLeadId()).map(com.arudra.crm.entity.Lead::getName).orElse("the lead")
                    : "the lead";
            String msg = "Requirement for " + customer + " was collected by " + who + " (office)."
                    + (next != null ? " Next: " + next.getTaskName() + "." : "");
            for (User h : holders.values()) {
                notificationService.dispatch("Task completed by office", msg, "TASK", h.getId(),
                        next != null ? "/employee/tasks/" + next.getId() : "/employee/tasks");
            }
        }
        if (!nextUnassigned || holders.isEmpty()) return null;
        User assigner = by != null ? by : holders.values().iterator().next();
        return new Object[]{next.getId(), new ArrayList<>(holders.keySet()), assigner.getId()};
    }

    /** Closes a call follow-up task once its outcome has been recorded on the call recording. */
    @Transactional
    public Task closeCallFollowUp(Long taskId, User by) {
        Task task = getTask(taskId);
        if ("COMPLETED".equals(task.getStatus())) return task;
        return finalizeTaskCompletion(task, by);
    }

    private Task finalizeTaskCompletion(Task task, User byEmployee) {
        Task saved = taskLifecycle.close(task);
        // The one shared execution task closing → the project is 100% complete.
        completeProjectForExecutionTask(saved);

        String message = "\"" + task.getTaskName() + "\" is complete";
        for (Long mgr : managersForTask(task)) {
            notificationService.dispatch("Task Completed", message, "TASK", mgr, "/tasks");
        }
        notificationService.dispatchToAdmins("Task Completed", message, "TASK", "/tasks",
                byEmployee != null ? byEmployee.getId() : null);

        workflowTriggerService.onTaskCompleted(saved);
        // Apply any captured lead-task form data onto the lead now that the task is truly done.
        eventPublisher.publishEvent(new com.arudra.crm.event.LeadTaskCompletedEvent(saved.getId()));
        return saved;
    }

    /**
     * Field employee flags that another site visit is needed. Spawns a fresh, dated
     * "Site Visit & Measurement" task (a repeat attempt) and closes the current one — WITHOUT touching
     * the Measurement lifecycle, so {@code onMeasurementCompleted} never fires and the BOQ & Quotation
     * step stays locked until the final visit is finished normally. The new task is spawned BEFORE this
     * one is closed, so the phase keeps an open task and the workflow does not advance.
     */
    @Transactional
    @LogActivity(module = "EMPLOYEE_TASK", action = "REVISIT")
    public Task scheduleRevisit(Long taskId, User employee, LocalDate nextVisitDate, String notes) {
        Task task = getTask(taskId);
        String code = task.getTaskTemplate() != null ? task.getTaskTemplate().getCode() : null;
        if (!"TT_VISIT_MEASURE".equals(code) || task.getLeadId() == null) {
            throw new IllegalStateException("Another visit can only be scheduled from a Site Visit & Measurement task.");
        }
        long visits = taskRepository.findByLeadId(task.getLeadId()).stream()
                .filter(t -> t.getTaskTemplate() != null && "TT_VISIT_MEASURE".equals(t.getTaskTemplate().getCode()))
                .count();
        taskGenerationService.spawnRepeatLeadTask(task.getLeadId(), "TT_VISIT_MEASURE", nextVisitDate,
                "Site Visit & Measurement (Revisit " + visits + ")", employee);
        // Close this attempt (records it) without completing the Measurement → no BOQ advance.
        return finalizeTaskCompletion(task, employee);
    }

    /** Lead-scoped revisit: resolve the lead's open Site Visit & Measurement task, then schedule the
     *  next visit. Used by the in-portal visit screen, which is opened by leadId (no task id). */
    @Transactional
    public Task scheduleRevisitForLead(Long leadId, User employee, LocalDate nextVisitDate, String notes) {
        Task current = taskRepository.findByLeadId(leadId).stream()
                .filter(t -> t.getTaskTemplate() != null && "TT_VISIT_MEASURE".equals(t.getTaskTemplate().getCode()))
                .filter(t -> !"COMPLETED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus()))
                .max(Comparator.comparing(Task::getId))
                .orElseThrow(() -> new IllegalStateException("No open Site Visit & Measurement task for this lead."));
        return scheduleRevisit(current.getId(), employee, nextVisitDate, notes);
    }

    /**
     * Employee (or admin) closes the deal straight from the BOQ & Quotation task: approve the lead's
     * latest quotation and convert it to a project, recording an optional advance as the project's first
     * payment. Both an advance and a plain approve (no advance) convert. Conversion drives the workflow
     * (onProjectCreated closes the lead workflow and this task). Lead-scoped because the in-portal
     * BOQ & Quotation screen is opened by leadId.
     */
    @Transactional
    @LogActivity(module = "EMPLOYEE_TASK", action = "CONVERT_PROJECT")
    public List<Project> convertLeadToProject(Long leadId, User employee, BigDecimal advanceAmount, String advanceMethod) {
        if (leadId == null) {
            throw new IllegalStateException("No lead linked to this task.");
        }
        List<Quotation> quotes = quotationRepository.findByLeadIdOrderByCreatedAtDesc(leadId);
        Quotation quote = quotes.stream().filter(q -> !"REVISED".equals(q.getStatus())).findFirst()
                .orElse(quotes.isEmpty() ? null : quotes.get(0));
        // Combined Quote page: the customer agreed to what is ticked on the sheet. Approve it the same way
        // the office does — final sync from the sheet, sheet locked, quotation approved — making the
        // quotation first if it was never shared. Older flows (no sheet behind it) keep the header path.
        Long sheetId = quote != null && quote.getBoq() != null ? quote.getBoq().getId() : null;
        if (quote == null) {
            sheetId = boqRepository.findByLeadIdAndIsDeletedFalseOrderByIdDesc(leadId).stream()
                    .filter(b -> !Boolean.FALSE.equals(b.getIsLatestVersion()))
                    .map(Boq::getId).findFirst().orElse(null);
        }
        if (sheetId != null && (quote == null || QuotationService.isLive(quote))) {
            quote = quoteWorkspaceService.customerApproval(sheetId, employee);
        }
        if (quote == null || quote.getId() == null) {
            throw new IllegalStateException("No quotation found for this lead. Create the quotation first.");
        }
        // The lead already runs a project (made from an earlier quote): this quote updates that SAME project
        // as a quote change instead of creating a second one. Admins / project managers apply it straight
        // away; a field employee's update waits for an admin to approve it on the lead's Quote step.
        Map<String, Object> leadProject = sheetId != null && quote.getProject() == null && !"CONVERTED".equals(quote.getStatus())
                ? projectQuoteChangeService.leadProject(sheetId) : Map.of();
        if (!leadProject.isEmpty()) {
            Project project = projectService.getProjectById(((Number) leadProject.get("projectId")).longValue());
            if (canChangeProjectQuote(employee)) {
                Map<String, Object> applied = projectQuoteChangeService.applyLeadSheet(sheetId, employee);
                Long newQuoteId = applied.get("newQuotationId") instanceof Number n ? n.longValue()
                        : project.getQuotation() != null ? project.getQuotation().getId() : null;
                financeService.recordConversionAdvance(newQuoteId, project, advanceAmount, advanceMethod, employee);
                return List.of(project);
            }
            return List.of(requestProjectUpdate(leadId, quote, project, employee, advanceAmount, advanceMethod));
        }
        // A field employee's new project waits for an admin (ProjectConversionRequestService) — only
        // admins / project managers create it straight away.
        if (!ProjectConversionRequestService.canDecide(employee)) {
            throw new IllegalStateException("Send it to the admin for approval — the project is created once an admin approves it.");
        }
        // Employee/admin approval: promote the header to APPROVED so conversion's guard passes
        // (convertToProject also normalizes item-level statuses).
        if (!"APPROVED".equals(quote.getStatus()) && !"CONVERTED".equals(quote.getStatus())) {
            quote.setStatus("APPROVED");
            quotationRepository.save(quote);
        }
        return quotationService.convertToProjectWithAdvance(quote.getId(), null, employee, advanceAmount, advanceMethod);
    }

    /** Admins and project managers may change a running project's quote (same rule as the project tab). */
    private static boolean canChangeProjectQuote(User user) {
        return user != null && user.getRoles() != null && user.getRoles().stream()
                .anyMatch(r -> "ROLE_ADMIN".equals(r.getName()));
    }

    /**
     * A field employee's "Update Project": the customer-approved quote is marked as waiting for an admin
     * (who applies it with "Update Project" on the lead's Quote step), the advance is recorded on the
     * project as a PENDING_APPROVAL payment, and admins are notified. Nothing on the project changes yet.
     */
    private Project requestProjectUpdate(Long leadId, Quotation quote, Project project, User employee,
                                         BigDecimal advanceAmount, String advanceMethod) {
        quote.setInternalApprovalStatus(PROJECT_UPDATE_REQUESTED);
        quotationRepository.save(quote);

        String advanceNote = "";
        if (advanceAmount != null && advanceAmount.signum() > 0 && project.getCustomer() != null) {
            CustomerPayment payment = new CustomerPayment();
            payment.setCustomer(project.getCustomer());
            payment.setProject(project);
            payment.setAmount(advanceAmount);
            payment.setPaymentType("PARTIAL");
            payment.setStatus("PENDING_APPROVAL");
            payment.setPaymentDate(LocalDate.now());
            payment.setPaymentMethod(advanceMethod != null ? advanceMethod : "Cash");
            payment.setCollectedBy(employee);
            payment.setRemarks("Advance collected with quote " + quote.getQuotationNumber() + " by " + employee.getName());
            financeService.recordPayment(payment, employee);
            advanceNote = " Advance of ₹" + advanceAmount.toPlainString() + " recorded, waiting for approval on Payments.";
        }

        String who = employee.getName() != null ? employee.getName() : "An employee";
        ProjectActivityLog log = new ProjectActivityLog();
        log.setProject(project);
        log.setUser(employee);
        log.setRole("Quote change");
        log.setDescription(who + " asked to update this project to quote " + quote.getQuotationNumber()
                + " (₹" + (quote.getGrandTotal() != null ? quote.getGrandTotal().toPlainString() : "0")
                + ") — waiting for admin approval." + advanceNote);
        projectActivityLogRepository.save(log);

        notificationService.dispatchToAdmins("Project update needs approval",
                who + " wants to update project " + project.getProjectCode() + " to quote " + quote.getQuotationNumber()
                        + ". Review it on the lead's Quote step and press Update Project." + advanceNote,
                "PROJECT", "/leads/" + leadId + "?tab=journey", employee.getId());
        return project;
    }

    /** Quotation.internalApprovalStatus while a field employee's project update waits for an admin. */
    public static final String PROJECT_UPDATE_REQUESTED = "PROJECT_UPDATE_REQUESTED";

    private boolean allActiveAssignmentsCompleted(Task task) {
        List<TaskAssignment> active = assignmentRepository.findByTaskId(task.getId()).stream()
                .filter(a -> !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()))
                .collect(Collectors.toList());
        return !active.isEmpty() && active.stream().allMatch(a -> "COMPLETED".equals(a.getStatus()));
    }

    @LogActivity(module = "EMPLOYEE_TASK", action = "APPROVE")
    public Task approveCompletion(Long taskId, User manager) {
        Task task = taskLifecycle.close(getTask(taskId));
        // Admin sign-off on the shared execution task marks the project 100% complete.
        completeProjectForExecutionTask(task);
        for (TaskAssignment a : assignmentRepository.findByTaskId(taskId)) {
            if (!"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus())) {
                notificationService.dispatch("Task Approved", "\"" + task.getTaskName() + "\" was approved by your manager.",
                        "TASK", a.getEmployee().getId(), "/employee/tasks/" + taskId);
            }
        }

        // Drive the workflow forward: unlock dependents / advance the phase (no-op for manual tasks).
        workflowTriggerService.onTaskCompleted(task);
        // Manager approved → apply the captured form data onto the lead/project.
        eventPublisher.publishEvent(new com.arudra.crm.event.LeadTaskCompletedEvent(task.getId()));
        return task;
    }

    @LogActivity(module = "EMPLOYEE_TASK", action = "REJECT")
    public Task rejectCompletion(Long taskId, User manager, String remarks) {
        Task task = getTask(taskId);
        task.setStatus("REWORK");
        taskRepository.save(task);
        for (TaskAssignment a : assignmentRepository.findByTaskId(taskId)) {
            if ("COMPLETED".equals(a.getStatus())) {
                a.setStatus("REWORK");
                a.setRemarks(remarks);
                assignmentRepository.save(a);
                notificationService.dispatch("Rework Requested", "\"" + task.getTaskName() + "\" needs rework: " + remarks,
                        "TASK", a.getEmployee().getId(), "/employee/tasks/" + taskId);
            }
        }
        return task;
    }

    // ---------------------------------------------------------------- Progress / checklist

    @LogActivity(module = "EMPLOYEE_TASK", action = "PROGRESS")
    public Map<String, Object> addProgress(Long taskId, User employee, Integer progressPercent, String remarks,
                                           Integer timeSpentMinutes, List<Map<String, Object>> mediaItems) {
        assertTaskEditableBy(taskId, employee);
        Task task = getTask(taskId);
        TaskProgressUpdate update = new TaskProgressUpdate();
        update.setTask(task);
        update.setEmployee(employee);
        update.setProgressPercent(progressPercent);
        update.setRemarks(remarks);
        update.setTimeSpentMinutes(timeSpentMinutes);

        if (mediaItems != null) {
            List<TaskProgressMedia> media = new ArrayList<>();
            for (Map<String, Object> item : mediaItems) {
                TaskProgressMedia m = new TaskProgressMedia();
                m.setProgressUpdate(update);
                m.setMediaType(String.valueOf(item.get("mediaType")));
                m.setFileUrl(String.valueOf(item.get("fileUrl")));
                if (item.get("caption") != null) m.setCaption(String.valueOf(item.get("caption")));
                if (item.get("latitude") != null) m.setLatitude(Double.valueOf(item.get("latitude").toString()));
                if (item.get("longitude") != null) m.setLongitude(Double.valueOf(item.get("longitude").toString()));
                media.add(m);
            }
            update.setMedia(media);
        }

        if (timeSpentMinutes != null && timeSpentMinutes > 0) {
            double addHours = timeSpentMinutes / 60.0;
            task.setActualHours((task.getActualHours() == null ? 0 : task.getActualHours()) + addHours);
            taskRepository.save(task);
        }

        TaskProgressUpdate saved = progressUpdateRepository.save(update);
        // On the shared project execution task the slider IS the project's overall % — push it through
        // (replacing the item→room→phase rollup) so the project card and billing automation react.
        syncProjectExecutionProgress(task, progressPercent);
        return toProgressSummary(saved);
    }

    /** True when the task is the project's single shared "Project Execution" task. */
    private boolean isExecutionTask(Task task) {
        return task != null && task.getTaskTemplate() != null
                && ProjectService.EXECUTION_TEMPLATE_CODE.equals(task.getTaskTemplate().getCode());
    }

    /**
     * For the single "Project Execution" task, mirror its manual % onto the project — capped at 99%,
     * because the project reaches 100% only when an admin approves the task's completion.
     */
    private void syncProjectExecutionProgress(Task task, Integer pct) {
        if (pct == null || task.getProject() == null || !isExecutionTask(task)) return;
        // Product-tracked projects compute their % from the work lines instead of the slider.
        if (projectWorkService.hasWorkLines(task.getProject().getId())) return;
        Project p = task.getProject();
        p.setProgress(Math.max(0, Math.min(99, pct)));
        projectRepository.save(p);
        eventPublisher.publishEvent(new com.arudra.crm.event.ProjectProgressChangedEvent(p.getId()));
    }

    /** Submitting the execution task for approval parks the project at 99% (pending admin sign-off). */
    private void markProjectPendingApproval(Task task) {
        if (task.getProject() == null || !projectWorkService.isClosingTask(task)) return;
        Project p = task.getProject();
        p.setProgress(99);
        projectRepository.save(p);
        eventPublisher.publishEvent(new com.arudra.crm.event.ProjectProgressChangedEvent(p.getId()));
    }

    /** Admin approval of the execution task marks the project 100% complete. */
    private void completeProjectForExecutionTask(Task task) {
        if (task.getProject() == null || !projectWorkService.isClosingTask(task)) return;
        Project p = task.getProject();
        p.setProgress(100);
        if (!"CANCELLED".equalsIgnoreCase(p.getStatus()) && !"CLOSED".equalsIgnoreCase(p.getStatus())) {
            p.setStatus("COMPLETED");
        }
        projectRepository.save(p);
        eventPublisher.publishEvent(new com.arudra.crm.event.ProjectProgressChangedEvent(p.getId()));
    }

    /**
     * Record an amount the customer paid, collected against the project's execution task. Persisted as a
     * PENDING_APPROVAL customer payment — it shows on the task as "entered, awaiting verification" and is
     * confirmed (and posted to the ledger) only when an admin approves it from Finance.
     */
    @Transactional
    public Map<String, Object> collectPayment(Long taskId, User employee, java.math.BigDecimal amount,
                                              String method, String note) {
        return collectPayment(taskId, employee, amount, method, note, null, null);
    }

    public Map<String, Object> collectPayment(Long taskId, User employee, java.math.BigDecimal amount,
                                              String method, String note, String reference, String receiptUrl) {
        assertTaskEditableBy(taskId, employee);
        Task task = getTask(taskId);
        if (task.getProject() == null || task.getProject().getCustomer() == null) {
            throw new IllegalStateException("This task isn't linked to a customer to collect a payment against.");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalStateException("Enter a valid amount that was collected.");
        }
        CustomerPayment payment = new CustomerPayment();
        payment.setCustomer(task.getProject().getCustomer());
        payment.setProject(task.getProject());
        payment.setAmount(amount);
        payment.setPaymentType("PARTIAL");
        payment.setStatus("PENDING_APPROVAL");
        payment.setPaymentDate(LocalDate.now());
        payment.setPaymentMethod(method != null && !method.isBlank() ? method : "CASH");
        payment.setCollectedBy(employee);
        // The employee's own note, as typed — the report shows it back, so no boilerplate wrapped around it.
        payment.setRemarks(note != null && !note.isBlank() ? note.trim() : null);
        if (reference != null && !reference.isBlank()) payment.setReferenceNumber(reference.trim());
        if (receiptUrl != null && !receiptUrl.isBlank()) payment.setProofUrl(receiptUrl.trim());
        CustomerPayment saved = financeService.recordPayment(payment, employee);
        Map<String, Object> m = new HashMap<>();
        m.put("id", saved.getId());
        m.put("amount", saved.getAmount());
        m.put("status", saved.getStatus());
        m.put("paymentDate", saved.getPaymentDate());
        m.put("method", saved.getPaymentMethod());
        return m;
    }

    /** True when every checklist item on the task is ticked (an item-less task counts as done). */
    private boolean checklistItemsAllDone(Long taskId) {
        for (TaskChecklist cl : checklistRepository.findByTaskId(taskId)) {
            for (TaskChecklistItem it : checklistItemRepository.findByChecklistId(cl.getId())) {
                if (!Boolean.TRUE.equals(it.getIsCompleted())) return false;
            }
        }
        return true;
    }

    public Map<String, Object> toggleChecklistItem(Long checklistItemId, User employee) {
        TaskChecklistItem item = checklistItemRepository.findById(checklistItemId)
                .orElseThrow(() -> new RuntimeException("Checklist item not found"));
        if (item.getChecklist() != null && item.getChecklist().getTask() != null) {
            assertTaskEditableBy(item.getChecklist().getTask().getId(), employee);
        }
        item.setIsCompleted(!Boolean.TRUE.equals(item.getIsCompleted()));
        TaskChecklistItem saved = checklistItemRepository.save(item);
        return Map.of("id", saved.getId(), "content", saved.getContent(),
                "isCompleted", saved.getIsCompleted(), "orderIndex", saved.getOrderIndex());
    }

    public Map<String, Object> addChecklistItem(Long taskId, String checklistName, String content) {
        Task task = getTask(taskId);
        TaskChecklist checklist = checklistRepository.findByTaskId(taskId).stream()
                .filter(c -> c.getName().equalsIgnoreCase(checklistName))
                .findFirst()
                .orElseGet(() -> {
                    TaskChecklist c = new TaskChecklist();
                    c.setTask(task);
                    c.setName(checklistName);
                    return checklistRepository.save(c);
                });
        List<TaskChecklistItem> existingItems = checklistItemRepository.findByChecklistId(checklist.getId());
        TaskChecklistItem item = new TaskChecklistItem();
        item.setChecklist(checklist);
        item.setContent(content);
        item.setOrderIndex(existingItems.size());
        checklistItemRepository.save(item);

        // Build the summary from a fresh repository query rather than checklist.getItems() — that
        // collection may already be lazily initialized (session-cached) from before this save and
        // would silently omit the item just added.
        List<TaskChecklistItem> allItems = checklistItemRepository.findByChecklistId(checklist.getId());
        Map<String, Object> summary = new HashMap<>();
        summary.put("id", checklist.getId());
        summary.put("name", checklist.getName());
        summary.put("items", allItems.stream().map(i -> Map.of(
                "id", i.getId(), "content", i.getContent(), "isCompleted", i.getIsCompleted(), "orderIndex", i.getOrderIndex()
        )).toList());
        return summary;
    }

    // ---------------------------------------------------------------- Issues

    @LogActivity(module = "EMPLOYEE_TASK", action = "REPORT_ISSUE")
    public Map<String, Object> reportIssue(Long taskId, User employee, String issueType, String description) {
        assertTaskEditableBy(taskId, employee);
        Task task = getTask(taskId);
        TaskIssue issue = new TaskIssue();
        issue.setTask(task);
        issue.setEmployee(employee);
        issue.setIssueType(issueType);
        issue.setDescription(description);
        issue.setStatus("OPEN");
        TaskIssue saved = issueRepository.save(issue);

        if ("MATERIAL_SHORTAGE".equals(issueType) && !"WAITING_MATERIAL".equals(task.getStatus())) {
            task.setStatus("WAITING_MATERIAL");
            taskRepository.save(task);
        }

        List<Long> managerIds = managersForTask(task);
        for (Long managerId : managerIds) {
            notificationService.dispatch("Task Issue Reported",
                    employee.getName() + " reported " + issueType + " on \"" + task.getTaskName() + "\"",
                    "TASK", managerId, "/projects/" + task.getProject().getId());
        }
        return toIssueSummary(saved);
    }

    public List<Map<String, Object>> getIssues(Long taskId) {
        return issueRepository.findByTaskIdOrderByReportedAtDesc(taskId).stream()
                .map(this::toIssueSummary).toList();
    }

    // ---------------------------------------------------------------- Material usage

    @LogActivity(module = "EMPLOYEE_TASK", action = "MATERIAL_USAGE")
    public Map<String, Object> logMaterialUsage(Long taskId, User employee, Long productId, BigDecimal quantity, String remarks) {
        assertTaskEditableBy(taskId, employee);
        Task task = getTask(taskId);
        Product product = productRepository.findById(productId).orElseThrow(() -> new RuntimeException("Product not found"));

        TaskMaterialUsage usage = new TaskMaterialUsage();
        usage.setTask(task);
        usage.setProduct(product);
        usage.setQuantityUsed(quantity);
        usage.setUnit(product.getUnit());
        usage.setUsedBy(employee);
        usage.setRemarks(remarks);
        TaskMaterialUsage saved = materialUsageRepository.save(usage);

        inventoryService.deductReservedStock(productId, quantity.intValue(), "TASK", taskId);
        return toMaterialUsageSummary(saved);
    }

    // ---------------------------------------------------------------- Check-in / check-out

    public Map<String, Object> checkIn(Long taskId, User employee, Double latitude, Double longitude, String locationLabel) {
        assertTaskEditableBy(taskId, employee);
        Task task = getTask(taskId);
        TaskCheckIn checkIn = new TaskCheckIn();
        checkIn.setTask(task);
        checkIn.setEmployee(employee);
        checkIn.setCheckInTime(LocalDateTime.now());
        checkIn.setCheckInLatitude(latitude);
        checkIn.setCheckInLongitude(longitude);
        checkIn.setLocationLabel(locationLabel);
        return toCheckInSummary(checkInRepository.save(checkIn));
    }

    /**
     * Field employee standing at the customer's site saves their GPS position as the lead's map pin, so
     * "Navigate to site" works for everyone afterwards. Only someone on the task can do it.
     */
    @Transactional
    public Map<String, Object> saveSiteLocation(Long taskId, User employee, Double latitude, Double longitude) {
        return saveSiteLocation(taskId, employee, latitude, longitude, Map.of());
    }

    /**
     * Saves the employee's live GPS position as the lead's map pin. {@code address} carries what the phone
     * looked up for that spot (address/city/district/state/pincode) — each fills the lead only where it's blank,
     * so a GPS tap never overwrites an address someone typed.
     */
    public Map<String, Object> saveSiteLocation(Long taskId, User employee, Double latitude, Double longitude,
                                                Map<String, String> address) {
        if (latitude == null || longitude == null || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
            throw new IllegalArgumentException("A valid latitude and longitude are required");
        }
        com.arudra.crm.entity.Lead lead = leadForOpenTask(taskId, employee, "save the site location");
        String pin = String.format(java.util.Locale.ROOT, "https://www.google.com/maps?q=%.6f,%.6f", latitude, longitude);
        lead.setGoogleMapLocation(pin);
        if (address != null) {
            fillIfBlank(lead.getAddress(), address.get("address"), lead::setAddress);
            fillIfBlank(lead.getCity(), address.get("city"), lead::setCity);
            fillIfBlank(lead.getDistrict(), address.get("district"), lead::setDistrict);
            fillIfBlank(lead.getState(), address.get("state"), lead::setState);
            fillIfBlank(lead.getPincode(), address.get("pincode"), lead::setPincode);
        }
        leadRepository.save(lead);
        return Map.of("googleMapLocation", pin);
    }

    private static void fillIfBlank(String current, String value, java.util.function.Consumer<String> setter) {
        if ((current == null || current.isBlank()) && value != null && !value.isBlank()) setter.accept(value.trim());
    }

    /**
     * The lead behind an open task the employee is actively on (a re-assigned employee can have an old
     * CANCELLED row + a new one, so look for an active row, not a unique one). {@code what} finishes the
     * "Take this task first to …" message.
     */
    public com.arudra.crm.entity.Lead leadForOpenTask(Long taskId, User employee, String what) {
        Task task = getTask(taskId);
        if ("COMPLETED".equals(task.getStatus()) || "CANCELLED".equals(task.getStatus())) {
            throw new IllegalStateException("This task is closed — you can't " + what + " from it.");
        }
        boolean onTask = assignmentRepository.findByTaskId(taskId).stream()
                .anyMatch(a -> a.getEmployee() != null && a.getEmployee().getId().equals(employee.getId())
                        && ACTIVE_ASSIGNMENT_STATUSES.contains(a.getStatus()) && !"COMPLETED".equals(a.getStatus()));
        if (!onTask) throw new IllegalStateException("Take this task first to " + what + ".");
        com.arudra.crm.entity.Lead lead = leadOf(task);
        if (lead == null) throw new IllegalStateException("This task has no lead to " + what + " on");
        return lead;
    }

    /**
     * The lead an employee may edit while working ANY open task on it (Collect Requirement or Measure &
     * Quote) — the combined lead workspace edits the requirement alongside the quote.
     */
    public com.arudra.crm.entity.Lead leadForOpenLeadWork(Long leadId, User employee, String what) {
        if (!isOnOpenLeadWork(leadId, employee)) throw new IllegalStateException("Take a task on this lead first to " + what + ".");
        return leadRepository.findById(leadId)
                .orElseThrow(() -> new IllegalStateException("This lead no longer exists."));
    }

    /** True while the employee is actively on an open task of this lead. */
    public boolean isOnOpenLeadWork(Long leadId, User employee) {
        return taskRepository.findByLeadId(leadId).stream()
                .filter(t -> !Boolean.TRUE.equals(t.getIsDeleted()))
                .filter(t -> !"COMPLETED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus()))
                .anyMatch(t -> assignmentRepository.findByTaskId(t.getId()).stream()
                        .anyMatch(a -> a.getEmployee() != null && a.getEmployee().getId().equals(employee.getId())
                                && ACTIVE_ASSIGNMENT_STATUSES.contains(a.getStatus()) && !"COMPLETED".equals(a.getStatus())));
    }

    private com.arudra.crm.entity.Lead leadOf(Task task) {
        Long leadId = task.getLeadId() != null ? task.getLeadId()
                : (task.getProject() != null && task.getProject().getLead() != null ? task.getProject().getLead().getId() : null);
        return leadId != null ? leadRepository.findById(leadId).orElse(null) : null;
    }

    // ---------------------------------------------------------------- Orders (stitching / installation)

    @Autowired @org.springframework.context.annotation.Lazy
    private TaskChecklistService taskChecklistService;

    static final String INSTALL_STEPS_CHECKLIST = "Installation steps";
    static final List<String> INSTALL_STEPS = List.of(
            "Fitted as per the order", "Checked with the customer", "Work area cleaned", "Completion photo taken");

    /** The tailor on a stitching task moves its order one step on (Order → Process → Completed) from the task. */
    @Transactional
    public com.arudra.crm.dto.BundleView advanceOrder(Long taskId, User employee, String note, String photoUrl) {
        com.arudra.crm.dto.BundleView order = orderOnTask(taskId, employee);
        String next = order.nextStatus;
        if (next == null || BundleService.DELIVERED.equals(next)) {
            throw new IllegalStateException("Order " + order.code + " is completed — it is handed over from Orders.");
        }
        com.arudra.crm.dto.BundleRequests.Move move = new com.arudra.crm.dto.BundleRequests.Move();
        move.status = next;
        move.note = note;
        move.photoUrl = photoUrl;
        return bundleService.move(order.id, move, employee, false);
    }

    /** Finishes / reopens one item of the task's order, or sets its progress (0-100; 100 = done). */
    @Transactional
    public com.arudra.crm.dto.BundleView setOrderItemDone(Long taskId, Long itemId, Boolean done, Integer progress, User employee) {
        com.arudra.crm.dto.BundleView order = orderOnTask(taskId, employee);
        com.arudra.crm.dto.BundleRequests.ItemUpdate u = new com.arudra.crm.dto.BundleRequests.ItemUpdate();
        u.id = itemId;
        u.done = done;
        u.progress = progress;
        com.arudra.crm.dto.BundleRequests.Update req = new com.arudra.crm.dto.BundleRequests.Update();
        req.items = List.of(u);
        return bundleService.update(order.id, req, employee);
    }

    /** Adds a remark (text and/or comma-separated photo URLs) to the task's order. */
    @Transactional
    public com.arudra.crm.dto.BundleView addOrderRemark(Long taskId, User employee, String note, String photoUrls, String audioUrl) {
        com.arudra.crm.dto.BundleView order = orderOnTask(taskId, employee);
        bundleService.addRemark(order.id, employee, note, photoUrls, audioUrl);
        return bundleService.orderForTask(taskId);
    }

    /** The task's order, when the employee works this task (managers may act on any). */
    private com.arudra.crm.dto.BundleView orderOnTask(Long taskId, User employee) {
        Task task = getTask(taskId);
        com.arudra.crm.dto.BundleView order = bundleService.orderForTask(taskId);
        if (order == null) throw new IllegalStateException("This task has no order.");
        boolean manager = employee != null && employee.getRoles() != null && employee.getRoles().stream()
                .anyMatch(r -> "ROLE_ADMIN".equals(r.getName()));
        boolean onTask = employee != null && assignmentRepository.findByTaskId(task.getId()).stream()
                .anyMatch(a -> a.getEmployee() != null && a.getEmployee().getId().equals(employee.getId())
                        && ACTIVE_ASSIGNMENT_STATUSES.contains(a.getStatus()));
        if (!manager && !onTask) throw new IllegalStateException("Take this task first to update the order.");
        return order;
    }

    // ---------------------------------------------------------------- Lead photos (from the task page)

    private static final java.util.Set<String> IMAGE_EXT =
            java.util.Set.of("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp");

    private static boolean isImageDoc(LeadDocument d) {
        if (d.getFileUrl() == null) return false;
        if ("image".equalsIgnoreCase(d.getDocumentType()) || "photo".equalsIgnoreCase(d.getDocumentType())) return true;
        String name = (d.getFileName() != null ? d.getFileName() : d.getFileUrl()).split("\\?")[0];
        int dot = name.lastIndexOf('.');
        return dot >= 0 && IMAGE_EXT.contains(name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT));
    }

    private static Map<String, Object> photoRow(LeadDocument d, User me) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", d.getId());
        m.put("fileUrl", d.getFileUrl());
        m.put("fileName", d.getFileName());
        m.put("category", d.getCategory());
        m.put("uploadedByName", d.getUploadedBy() != null ? d.getUploadedBy().getName() : null);
        m.put("createdAt", d.getCreatedAt());
        m.put("mine", me != null && d.getUploadedBy() != null && me.getId().equals(d.getUploadedBy().getId()));
        return m;
    }

    /** Every photo on the task's lead, newest first. */
    public Map<String, Object> projectFiles(Long taskId) {
        Task task = getTask(taskId);
        if (task.getProject() == null) return Map.of("files", List.of(), "total", 0);
        return projectFilesService.listFiles(task.getProject().getId());
    }

    /** Rename / replace-file / delete of an uploaded project document, only for the task's own project. */
    @Transactional
    public void editProjectDocument(Long taskId, Long docId, String action, Map<String, String> body) {
        Task task = getTask(taskId);
        com.arudra.crm.entity.ProjectDocument doc = projectDocumentRepository.findById(docId)
                .orElseThrow(() -> new RuntimeException("Document not found"));
        if (task.getProject() == null || doc.getProject() == null
                || !task.getProject().getId().equals(doc.getProject().getId())) {
            throw new IllegalArgumentException("This document is not on the task's project");
        }
        switch (action) {
            case "delete" -> projectService.deleteDocument(docId);
            case "file" -> projectService.replaceDocumentFile(docId, body.get("fileUrl"), body.get("fileName"));
            default -> projectService.updateDocumentDetails(docId, body.get("fileName"), body.get("documentType"), body.get("remarks"));
        }
    }

    public List<Map<String, Object>> leadPhotos(Long taskId, User me) {
        com.arudra.crm.entity.Lead lead = leadOf(getTask(taskId));
        if (lead == null) return List.of();
        return leadDocumentRepository.findByLeadId(lead.getId()).stream()
                .filter(EmployeeTaskService::isImageDoc)
                .sorted(Comparator.comparing(LeadDocument::getId).reversed())
                .map(d -> photoRow(d, me))
                .collect(Collectors.toList());
    }

    /** Saves an uploaded photo straight onto the lead (its Documents tab), as a "Property Images" photo. */
    @Transactional
    public Map<String, Object> addLeadPhoto(Long taskId, User employee, String fileUrl, String fileName) {
        if (fileUrl == null || fileUrl.isBlank()) throw new IllegalArgumentException("fileUrl is required");
        com.arudra.crm.entity.Lead lead = leadForOpenTask(taskId, employee, "add photos");
        LeadDocument d = new LeadDocument();
        d.setLead(lead);
        d.setFileUrl(fileUrl);
        d.setFileName(fileName != null && !fileName.isBlank() ? fileName : "Site photo");
        d.setDocumentType("Image");
        d.setCategory("Property Images");
        d.setUploadedBy(employee);
        Map<String, Object> row = photoRow(leadDocumentRepository.save(d), employee);
        autoCompleteRequirement(taskId, lead, employee);
        return row;
    }

    /**
     * Collect Requirement with a photo AND a site address on the lead is done — close it so the workflow
     * opens Site Visit & Quote. Never lets the photo upload itself fail.
     */
    private void autoCompleteRequirement(Long taskId, com.arudra.crm.entity.Lead lead, User employee) {
        try {
            Task task = getTask(taskId);
            if (task.getTaskTemplate() == null || !COLLECT_REQUIREMENT_CODE.equals(task.getTaskTemplate().getCode())
                    || isClosed(task)) return;
            boolean hasAddress = (lead.getSiteAddress() != null && !lead.getSiteAddress().isBlank())
                    || (lead.getAddress() != null && !lead.getAddress().isBlank());
            if (!hasAddress) return;
            complete(taskId, employee, "Photo and site address added");
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(EmployeeTaskService.class)
                    .warn("Collect Requirement not auto-completed for task {}: {}", taskId, e.getMessage());
        }
    }

    /** Removes a photo the employee added themselves (others' photos are managed from the office). */
    @Transactional
    public void deleteLeadPhoto(Long taskId, Long documentId, User employee) {
        com.arudra.crm.entity.Lead lead = leadForOpenTask(taskId, employee, "remove photos");
        LeadDocument d = leadDocumentRepository.findById(documentId)
                .orElseThrow(() -> new IllegalArgumentException("Photo not found"));
        if (d.getLead() == null || !d.getLead().getId().equals(lead.getId())) {
            throw new IllegalArgumentException("Photo not found on this lead");
        }
        if (d.getUploadedBy() == null || !d.getUploadedBy().getId().equals(employee.getId())) {
            throw new IllegalStateException("You can only remove photos you added.");
        }
        leadDocumentRepository.delete(d);
    }

    public Map<String, Object> checkOut(Long taskId, User employee, Double latitude, Double longitude) {
        TaskCheckIn open = checkInRepository
                .findFirstByTaskIdAndEmployeeIdAndCheckOutTimeIsNullOrderByCheckInTimeDesc(taskId, employee.getId())
                .orElseThrow(() -> new RuntimeException("No open check-in for this task"));
        open.setCheckOutTime(LocalDateTime.now());
        open.setCheckOutLatitude(latitude);
        open.setCheckOutLongitude(longitude);
        return toCheckInSummary(checkInRepository.save(open));
    }

    // ---------------------------------------------------------------- Reports

    public Map<String, Object> getReportsSummary() {
        List<Task> all = taskRepository.findAll();
        LocalDate today = LocalDate.now();

        long completed = all.stream().filter(t -> "COMPLETED".equals(t.getStatus())).count();
        long delayed = all.stream().filter(t -> isOverdue(t, today)).count();
        long rework = all.stream().filter(t -> "REWORK".equals(t.getStatus())).count();
        double avgHours = all.stream()
                .filter(t -> t.getActualHours() != null && t.getActualHours() > 0)
                .mapToDouble(Task::getActualHours).average().orElse(0);

        Map<String, Long> completedByEmployee = new HashMap<>();
        for (Task t : all) {
            if (!"COMPLETED".equals(t.getStatus())) continue;
            for (TaskAssignment a : assignmentRepository.findByTaskId(t.getId())) {
                if ("COMPLETED".equals(a.getStatus()) && a.getEmployee() != null) {
                    String name = a.getEmployee().getName();
                    completedByEmployee.merge(name, 1L, Long::sum);
                }
            }
        }

        Map<String, Object> summary = new HashMap<>();
        summary.put("totalTasks", all.size());
        summary.put("completedTasks", completed);
        summary.put("delayedTasks", delayed);
        summary.put("reworkTasks", rework);
        summary.put("averageActualHours", Math.round(avgHours * 100.0) / 100.0);
        summary.put("completedByEmployee", completedByEmployee);
        return summary;
    }

    // ---------------------------------------------------------------- Helpers

    private Task getTask(Long id) {
        return taskRepository.findById(id).orElseThrow(() -> new RuntimeException("Task not found"));
    }

    private TaskAssignment getAssignment(Long taskId, Long employeeId) {
        return assignmentRepository.findByTaskIdAndEmployeeId(taskId, employeeId)
                .orElseThrow(() -> new RuntimeException("You are not assigned to this task"));
    }

    private List<TaskAssignment> activeAssignments(Long employeeId) {
        return assignmentRepository.findByEmployeeId(employeeId).stream()
                .filter(a -> ACTIVE_ASSIGNMENT_STATUSES.contains(a.getStatus()))
                .collect(Collectors.toList());
    }

    /**
     * What the employee To-Do hides even while the task is still open:
     * <ul>
     *   <li>Collect Requirement under 10% collected, or once the lead's quote task exists;</li>
     *   <li>any lead task once the lead is a project;</li>
     *   <li>project tasks once the project is COMPLETED (handover) or CANCELLED — service requests excepted.</li>
     * </ul>
     * Closed tasks always pass (they are history). One instance per request — it caches lead lookups.
     */
    /** The Measure & Quote stage tasks — once one is open, Collect Requirement leaves the To-Do. */
    public static final Set<String> QUOTE_STAGE_CODES = Set.of("TT_MEASURE_QUOTE", "TT_VISIT_MEASURE",
            "TT_BOQ_QUOTE", "TT_GENERATE_QUOTE", "TT_SCHEDULE_VISIT", "TT_CONDUCT_VISIT", "TT_MEASURE_SITE");

    /** Auto-task templates removed from the employee tab only: BOQ & Quotation, quote send/follow-up, Installation. */
    private static final Set<String> EMPLOYEE_HIDDEN_CODES = Set.of("TT_BOQ_QUOTE", "TT_GENERATE_QUOTE",
            "TT_SEND_QUOTE", "TT_FOLLOWUP_QUOTE", "TT_PM_INSTALLATION");

    private class TodoFilter {
        private final Map<Long, com.arudra.crm.entity.Lead> leads = new HashMap<>();
        private final Map<Long, List<Task>> leadTasks = new HashMap<>();

        boolean shows(Task t) { return shows(t, false); }

        /** A task of a lead parked under Later Follow-ups. */
        boolean parked(Task t) {
            if (t.getProject() != null || t.getLeadId() == null) return false;
            com.arudra.crm.entity.Lead lead = leads.computeIfAbsent(t.getLeadId(),
                    id -> leadRepository.findById(id).orElse(null));
            return lead != null && lead.getLaterSince() != null;
        }

        /** {@code assignedByOffice}: an admin put this task on the employee, so the 10% requirement hold-back doesn't apply. */
        boolean shows(Task t, boolean assignedByOffice) {
            if (isClosed(t)) return true;
            // Retired steps never appear in the employee To-Do (the office still sees them).
            if (t.getTaskTemplate() != null && EMPLOYEE_HIDDEN_CODES.contains(t.getTaskTemplate().getCode())) return false;
            // The plain handover-stage "Installation" task (no template) is retired from the employee tab too.
            if (t.getTaskTemplate() == null && t.getProject() != null && t.getTaskName() != null
                    && "Installation".equalsIgnoreCase(t.getTaskName().trim())) return false;
            if (t.getProject() != null) {
                if ("SERVICE_REQUEST".equals(t.getSource())) return true;
                String ps = t.getProject().getStatus() == null ? "" : t.getProject().getStatus().toUpperCase();
                return !ps.equals("COMPLETED") && !ps.equals("CANCELLED");
            }
            if (t.getLeadId() == null || t.getTaskTemplate() == null) return true;
            com.arudra.crm.entity.Lead lead = leads.computeIfAbsent(t.getLeadId(),
                    id -> leadRepository.findById(id).orElse(null));
            if (lead == null) return true;
            if ("Lost".equalsIgnoreCase(lead.getStatus())) return false; // lost lead: its to-dos leave the list
            if (Boolean.TRUE.equals(lead.getIsConverted())) return false;
            if (!COLLECT_REQUIREMENT_CODE.equals(t.getTaskTemplate().getCode())) return true;
            if (assignedByOffice) return true; // admin put it on this person: always in their plan
            if (lead.getRequirementPercent() < 10) return false;
            boolean quoteTaskOpen = leadTasks.computeIfAbsent(t.getLeadId(), taskRepository::findByLeadId).stream()
                    .anyMatch(o -> !Boolean.TRUE.equals(o.getIsDeleted()) && !isClosed(o)
                            && o.getProject() == null && o.getTaskTemplate() != null
                            && QUOTE_STAGE_CODES.contains(o.getTaskTemplate().getCode()));
            return !quoteTaskOpen;
        }
    }

    private static boolean isClosed(Task t) {
        return "COMPLETED".equals(t.getStatus()) || "CANCELLED".equals(t.getStatus());
    }

    private boolean isOverdue(Task t, LocalDate today) {
        return t.getDueDate() != null && t.getDueDate().isBefore(today) && !"COMPLETED".equals(t.getStatus()) && !"CANCELLED".equals(t.getStatus());
    }

    /**
     * Derived scheduling state — never mutates {@code status} (spec §16/26): ON_TRACK, DUE_SOON
     * (within 2 days) or OVERDUE. Closed tasks are always ON_TRACK.
     */
    private String dueState(Task t, LocalDate today) {
        if (t.getDueDate() == null || "COMPLETED".equals(t.getStatus()) || "CANCELLED".equals(t.getStatus())) {
            return "ON_TRACK";
        }
        if (t.getDueDate().isBefore(today)) return "OVERDUE";
        if (!t.getDueDate().isAfter(today.plusDays(2))) return "DUE_SOON";
        return "ON_TRACK";
    }

    private Task recomputeAndSave(Task task) {
        recomputeTaskStatus(task);
        return taskRepository.save(task);
    }

    /** Derives the manager-facing Task.status from the set of per-employee TaskAssignment statuses. */
    private void recomputeTaskStatus(Task task) {
        recomputeFromAssignments(task);
        // A bundle's task follows the bundle (scanned through its work steps), not its assignments.
        if ("BUNDLE".equals(task.getSource()) && task.getId() != null) {
            bundleRepository.findFirstByTaskIdAndIsDeletedFalse(task.getId())
                    .ifPresent(b -> BundleService.applyBundleStatus(task, b.getStatus()));
        }
    }

    private void recomputeFromAssignments(Task task) {
        List<TaskAssignment> assignments = assignmentRepository.findByTaskId(task.getId()).stream()
                .filter(a -> !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()))
                .collect(Collectors.toList());
        if (assignments.isEmpty()) {
            return;
        }
        boolean allCompleted = assignments.stream().allMatch(a -> "COMPLETED".equals(a.getStatus()));
        if (allCompleted) {
            task.setStatus("WAITING_APPROVAL");
            return;
        }
        if (assignments.stream().anyMatch(a -> "WAITING_MATERIAL".equals(a.getStatus()))) {
            task.setStatus("WAITING_MATERIAL");
            return;
        }
        if (assignments.stream().anyMatch(a -> "REWORK".equals(a.getStatus()))) {
            task.setStatus("REWORK");
            return;
        }
        if (assignments.stream().anyMatch(a -> "IN_PROGRESS".equals(a.getStatus()))) {
            task.setStatus("IN_PROGRESS");
            return;
        }
        if (assignments.stream().anyMatch(a -> "PAUSED".equals(a.getStatus()))) {
            task.setStatus("PAUSED");
            return;
        }
        if (assignments.stream().anyMatch(a -> "ACCEPTED".equals(a.getStatus()))) {
            task.setStatus("ACCEPTED");
            return;
        }
        task.setStatus("PENDING");
    }

    private List<Long> managersForTask(Task task) {
        List<Long> ids = new ArrayList<>();
        if (task.getProject() != null && task.getProject().getProjectManager() != null) {
            ids.add(task.getProject().getProjectManager().getId());
        }
        return ids;
    }

    private Map<String, Object> toCard(Task t, Long viewerEmployeeId) {
        Map<String, Object> card = new HashMap<>();
        card.put("id", t.getId());
        card.put("taskName", t.getTaskName());
        card.put("project", t.getProject() != null ? Map.of("id", t.getProject().getId(), "name", t.getProject().getProjectName()) : null);
        card.put("room", t.getRoom() != null ? t.getRoom().getRoomName() : null);
        card.put("floor", t.getRoom() != null ? t.getRoom().getFloorName() : null);
        card.put("itemName", resolveItemName(t));
        card.put("priority", t.getPriority());
        card.put("status", t.getStatus());
        card.put("dueDate", t.getDueDate());
        card.put("dueState", dueState(t, LocalDate.now())); // ON_TRACK | DUE_SOON | OVERDUE (derived, non-destructive)
        card.put("progressPercent", latestProgressPercent(t.getId()));
        card.put("closedByOffice", "COMPLETED".equals(t.getStatus())
                && commentRepository.existsByTaskIdAndRole(t.getId(), OFFICE_CLOSE_ROLE));
        // Orders lane: the order (stitching/making) or the orders to install, summarised for the list card.
        if ("BUNDLE".equals(t.getSource())) card.put("order", bundleService.orderCard(t.getId()));
        else if (t.getInvoiceId() != null) card.put("installOrder", bundleService.installInfo(t.getId()));

        // Who & where — so a pool card tells the employee the customer and site before they pick it up.
        com.arudra.crm.entity.Lead lead = t.getLeadId() != null ? leadRepository.findById(t.getLeadId()).orElse(null) : null;
        String customer = null;
        if (t.getProject() != null && t.getProject().getCustomer() != null) {
            customer = t.getProject().getCustomer().getName();
        } else if (lead != null) {
            customer = lead.getName();
        }
        card.put("customer", customer);
        String location = t.getProject() != null ? siteAddressText(t.getProject())
                : (lead != null ? (isNotBlank(lead.getCity()) ? lead.getCity() : lead.getAddress()) : null);
        card.put("location", location);
        // What the customer asked for (lead tasks) — e.g. "Mosquito Net" · "Door Type" on the card.
        // Project tasks fall back to the lead the project was converted from.
        com.arudra.crm.entity.Lead reqLead = lead != null ? lead : (t.getProject() != null ? t.getProject().getLead() : null);
        card.put("requirementCategory", reqLead != null ? reqLead.getRequirementCategory() : null);
        card.put("requirementProduct", reqLead != null ? reqLead.getRequirementProduct() : null);
        // Ranking inputs for the employee plan: the lead's star rating and when this task was raised.
        card.put("leadRating", reqLead != null ? reqLead.getRating() : null);
        card.put("createdAt", t.getCreatedAt());
        card.put("completedDate", t.getCompletedDate()); // shown on the My Work "Completed" list
        // Assignment mode (SINGLE_EMPLOYEE / MULTIPLE_EMPLOYEES / TEAM) and the origin category lane.
        card.put("assignmentType", t.getAssignmentType());
        String[] cat = taskCategoryFor(t);
        card.put("category", cat[0]);
        card.put("categoryLabel", cat[1]);
        // Project lane: Execution ("in process") / Ready to Fit / Completed, same as the admin portfolio.
        card.put("workStage", t.getProject() != null && ("PROJECT".equals(cat[0]) || "FIELD_WORK".equals(cat[0]))
                ? projectWorkStage(t.getProject().getId()) : null);
        // Template code (TT_COLLECT_REQUIREMENT, TT_VISIT_MEASURE…) — splits lead tasks into app tabs.
        card.put("taskTypeCode", t.getTaskTemplate() != null ? t.getTaskTemplate().getCode() : null);
        // The Leads tab folds a lead's tasks into one card that opens the lead workspace.
        card.put("leadId", t.getLeadId());

        List<TaskAssignment> assignments = assignmentRepository.findByTaskId(t.getId());
        // Day the office handed this task to the viewer (null when they picked it themselves) — Today's
        // Plan shows an admin assignment on that day only.
        card.put("officeAssignedOn", viewerEmployeeId == null ? null : assignments.stream()
                .filter(a -> a.getEmployee() != null && viewerEmployeeId.equals(a.getEmployee().getId()))
                .filter(a -> !"CANCELLED".equals(a.getStatus()) && !"REJECTED".equals(a.getStatus()))
                // No assigner = the auto-assign sweep (a project on Auto-assign) — still the office's doing.
                .filter(a -> a.getAssignedBy() == null || !viewerEmployeeId.equals(a.getAssignedBy().getId()))
                .map(TaskAssignment::getAssignedDate).filter(java.util.Objects::nonNull)
                .map(d -> d.toLocalDate().toString()).findFirst().orElse(null));
        card.put("assignedEmployees", assignments.stream()
                .filter(a -> !"CANCELLED".equals(a.getStatus()))
                .map(a -> a.getEmployee() != null ? a.getEmployee().getName() : null)
                .collect(Collectors.toList()));

        // Data-entry hold: flag the card and, while it's held-but-not-started, expose when it will be
        // auto-released so the task board can show a live countdown timer.
        boolean dataEntry = isDataEntryLeadTask(t);
        card.put("dataEntry", dataEntry);
        card.put("holdExpiresAt", dataEntry ? holdExpiryFor(t, assignments) : null);

        if (viewerEmployeeId != null) {
            assignments.stream()
                    .filter(a -> a.getEmployee() != null && a.getEmployee().getId().equals(viewerEmployeeId))
                    // Re-picked tasks keep the old CANCELLED row — prefer the live one.
                    .min(java.util.Comparator.comparing((TaskAssignment a) -> "CANCELLED".equals(a.getStatus())))
                    .ifPresent(mine -> card.put("myAssignmentStatus", mine.getStatus()));
        }
        // Server-decided lifecycle (ACTIVE | SUBMITTED | DONE | CANCELLED) — the app never derives it.
        card.put("lifecycle", TaskLifecycleService.lifecycleOf(t, (String) card.get("myAssignmentStatus")));
        return card;
    }

    // projectId -> {expiresAtMillis, stage}; a task list shows many cards of one project, so avoid recomputing.
    private final java.util.concurrent.ConcurrentHashMap<Long, Object[]> workStageCache = new java.util.concurrent.ConcurrentHashMap<>();

    private String projectWorkStage(Long projectId) {
        long now = System.currentTimeMillis();
        Object[] hit = workStageCache.get(projectId);
        if (hit != null && (long) hit[0] > now) return (String) hit[1];
        String stage = null;
        try {
            Object s = projectWorkService.portfolioSummary(projectId).get("stage");
            stage = s != null ? s.toString() : null;
        } catch (Exception ignored) { /* no work lines / project gone — no tag */ }
        workStageCache.put(projectId, new Object[]{now + 20_000L, stage});
        return stage;
    }

    /** Origin lane for a task, mirroring the desktop board (SmartAssignmentService.taskCategory). */
    private String[] taskCategoryFor(Task t) {
        String source = t.getSource() == null ? "" : t.getSource().toUpperCase();
        if ("BUNDLE".equals(source)) return new String[]{"STITCHING", "Stitching"};
        if (t.getInvoiceId() != null) return new String[]{"INSTALLATION", "Installation"};
        if ("ENQUIRY".equals(source) || "SERVICE_REQUEST".equals(source)) return new String[]{"ENQUIRY", "Enquiry"};
        if ("CALL_RECORDING".equals(source))                     return new String[]{"CALL", "Call Follow-up"};
        if (t.getLeadId() != null) return new String[]{"LEAD", "Lead"};
        if (t.getGeneratedFromBoqItemId() != null) return new String[]{"FIELD_WORK", "Field Work"};
        if (t.getProject() != null) return new String[]{"PROJECT", "Project"};
        return new String[]{"OTHER", "Other"};
    }

    private String resolveItemName(Task t) {
        if (t.getRoom() == null || t.getGeneratedFromBoqItemId() == null) return null;
        return roomItemRepository.findByRoomIdAndBoqItemId(t.getRoom().getId(), t.getGeneratedFromBoqItemId())
                .map(ProjectRoomItem::getItemName).orElse(null);
    }

    private Integer latestProgressPercent(Long taskId) {
        return progressUpdateRepository.findByTaskIdOrderByCreatedAtDesc(taskId).stream()
                .map(TaskProgressUpdate::getProgressPercent)
                .filter(p -> p != null)
                .findFirst().orElse(null);
    }

    private Map<String, Object> toAssignmentSummary(TaskAssignment a) {
        Map<String, Object> m = new HashMap<>();
        m.put("employeeId", a.getEmployee() != null ? a.getEmployee().getId() : null);
        m.put("employeeName", a.getEmployee() != null ? a.getEmployee().getName() : null);
        m.put("role", a.getRole());
        m.put("status", a.getStatus());
        m.put("assignedDate", a.getAssignedDate());
        m.put("acceptedAt", a.getAcceptedAt());
        m.put("startedAt", a.getStartedAt());
        m.put("completedAt", a.getCompletedAt());
        return m;
    }

    private Map<String, Object> toChecklistSummary(TaskChecklist c) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", c.getId());
        m.put("name", c.getName());
        m.put("items", c.getItems().stream().map(i -> Map.of(
                "id", i.getId(), "content", i.getContent(), "isCompleted", i.getIsCompleted(), "orderIndex", i.getOrderIndex()
        )).collect(Collectors.toList()));
        return m;
    }

    private Map<String, Object> toCommentSummary(TaskComment c) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", c.getId());
        m.put("content", c.getContent());
        m.put("audioUrl", c.getAudioUrl());
        m.put("imageUrl", c.getImageUrl());
        m.put("workLineId", c.getWorkLineId());
        m.put("tagLabel", c.getTagLabel());
        m.put("mentionedUserIds", c.getMentionedUserIds());
        m.put("authorId", c.getAuthor() != null ? c.getAuthor().getId() : null);
        m.put("authorName", c.getAuthor() != null ? c.getAuthor().getName() : null);
        m.put("role", c.getRole());
        m.put("createdAt", c.getCreatedAt());
        return m;
    }

    private Map<String, Object> toIssueSummary(TaskIssue i) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", i.getId());
        m.put("issueType", i.getIssueType());
        m.put("description", i.getDescription());
        m.put("status", i.getStatus());
        m.put("employeeName", i.getEmployee() != null ? i.getEmployee().getName() : null);
        m.put("reportedAt", i.getReportedAt());
        m.put("resolvedAt", i.getResolvedAt());
        return m;
    }

    private Map<String, Object> toMaterialUsageSummary(TaskMaterialUsage u) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", u.getId());
        m.put("productName", u.getProduct() != null ? u.getProduct().getName() : null);
        m.put("quantityUsed", u.getQuantityUsed());
        m.put("unit", u.getUnit());
        m.put("usedByName", u.getUsedBy() != null ? u.getUsedBy().getName() : null);
        m.put("usedAt", u.getUsedAt());
        m.put("remarks", u.getRemarks());
        return m;
    }

    private Map<String, Object> toCheckInSummary(TaskCheckIn c) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", c.getId());
        m.put("employeeName", c.getEmployee() != null ? c.getEmployee().getName() : null);
        m.put("checkInTime", c.getCheckInTime());
        m.put("checkOutTime", c.getCheckOutTime());
        m.put("checkInLatitude", c.getCheckInLatitude());
        m.put("checkInLongitude", c.getCheckInLongitude());
        m.put("locationLabel", c.getLocationLabel());
        return m;
    }

    private Map<String, Object> toProgressSummary(TaskProgressUpdate p) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", p.getId());
        m.put("employeeName", p.getEmployee() != null ? p.getEmployee().getName() : null);
        m.put("progressPercent", p.getProgressPercent());
        m.put("remarks", p.getRemarks());
        m.put("timeSpentMinutes", p.getTimeSpentMinutes());
        m.put("createdAt", p.getCreatedAt());
        m.put("media", p.getMedia() == null ? List.of() : p.getMedia().stream().map(md -> Map.of(
                "mediaType", md.getMediaType(), "fileUrl", md.getFileUrl(), "caption", md.getCaption() == null ? "" : md.getCaption()
        )).collect(Collectors.toList()));
        return m;
    }
}
