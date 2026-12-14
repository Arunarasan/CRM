package com.arudra.crm.controller;

import com.arudra.crm.dto.lead.*;
import com.arudra.crm.entity.*;
import com.arudra.crm.security.CurrentUserService;
import com.arudra.crm.service.LeadService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/leads")
public class LeadController {

    private static final String READ = "hasAuthority('ROLE_ADMIN') or hasAuthority('LEAD_READ')";
    private static final String WRITE = "hasAuthority('ROLE_ADMIN') or hasAuthority('LEAD_WRITE')";
    private static final String DELETE = "hasAuthority('ROLE_ADMIN') or hasAuthority('LEAD_DELETE') or @leadAccessService.can('DELETE')";
    private static final String ASSIGN = "hasAuthority('ROLE_ADMIN') or hasAuthority('LEAD_ASSIGN') or @leadAccessService.can('TEAM')";
    private static final String CONVERT = "hasAuthority('ROLE_ADMIN') or hasAuthority('LEAD_CONVERT') or @leadAccessService.can('CONVERT')";

    @Autowired
    private LeadService leadService;

    @Autowired
    private CurrentUserService currentUserService;

    @Autowired
    private com.arudra.crm.service.LeadTaskFormService leadTaskFormService;

    @Autowired
    private com.arudra.crm.service.SmartAssignmentService smartAssignmentService;

    /** Structured data captured by employees completing this lead's workflow tasks (the Task Data log). */
    @GetMapping("/{id}/task-submissions")
    @PreAuthorize(READ)
    public ResponseEntity<java.util.List<java.util.Map<String, Object>>> getTaskSubmissions(@PathVariable Long id) {
        return ResponseEntity.ok(leadTaskFormService.getSubmissionsForLead(id));
    }

    /** The lead's auto-generated workflow tasks (Requirement → Site Visit → BOQ → Quotation), in order,
     *  so the lead profile's task-reminder panel can show and assign the same tasks as the global board. */
    @GetMapping("/{id}/workflow-tasks")
    @PreAuthorize(READ)
    public ResponseEntity<java.util.List<java.util.Map<String, Object>>> getWorkflowTasks(@PathVariable Long id) {
        return ResponseEntity.ok(smartAssignmentService.tasksForLead(id));
    }

    // =====================================================================
    // List / search / dashboard / board
    // =====================================================================

    @GetMapping
    @PreAuthorize(READ)
    public ResponseEntity<Page<Lead>> getAllLeads(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stage,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String leadType,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String temperature,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) Long assignedEmployeeId,
            @RequestParam(required = false) Boolean isConverted,
            @RequestParam(required = false) BigDecimal budgetMin,
            @RequestParam(required = false) BigDecimal budgetMax,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) Boolean followUpDue,
            @RequestParam(required = false) String enquiryType,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) java.util.List<String> categoryIn,
            @RequestParam(required = false) java.util.List<String> categoryNotIn,
            @RequestParam(required = false) String product,
            @RequestParam(required = false) String service,
            @RequestParam(required = false) Boolean hideLost,
            @RequestParam(required = false) String journeyStage,
            @RequestParam(required = false) Boolean noGpsPin,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false, defaultValue = "desc") String sortDir,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return ResponseEntity.ok(leadService.getLeads(search, status, stage, source, leadType,
                priority, temperature, city, assignedEmployeeId, isConverted,
                budgetMin, budgetMax, dateFrom, dateTo, followUpDue,
                enquiryType, category, categoryIn, categoryNotIn, product, service, hideLost, journeyStage, noGpsPin, sortBy, sortDir, page, size));
    }

    /** [{category, count}] for live leads (optionally one stage card); category is null for leads without one. */
    @GetMapping("/category-counts")
    @PreAuthorize(READ)
    public ResponseEntity<java.util.List<java.util.Map<String, Object>>> getCategoryCounts(
            @RequestParam(required = false) String journeyStage,
            @RequestParam(required = false) String status) {
        return ResponseEntity.ok(leadService.getCategoryCounts(journeyStage, status));
    }

    @GetMapping("/dashboard")
    @PreAuthorize(READ)
    public ResponseEntity<LeadDashboardDTO> getDashboardMetrics() {
        return ResponseEntity.ok(leadService.getDashboard());
    }

    /**
     * Time-boxed lead stats (entered / converted / lost / conversion rate) for a period. {@code from}
     * and {@code to} are ISO dates (inclusive of the day); omit both for all-time.
     */
    @GetMapping("/stats")
    @PreAuthorize(READ)
    public ResponseEntity<java.util.Map<String, Object>> getPeriodStats(
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to) {
        java.time.LocalDateTime start = from != null ? from.atStartOfDay() : java.time.LocalDate.of(2000, 1, 1).atStartOfDay();
        java.time.LocalDateTime end = to != null ? to.plusDays(1).atStartOfDay() : java.time.LocalDateTime.now().plusDays(1);
        return ResponseEntity.ok(leadService.getPeriodStats(start, end));
    }

    @GetMapping("/board")
    @PreAuthorize(READ)
    public ResponseEntity<List<LeadBoardColumnDTO>> getBoard(
            @RequestParam(required = false) Long assignedEmployeeId) {
        return ResponseEntity.ok(leadService.getBoard(assignedEmployeeId));
    }

    @GetMapping("/reports")
    @PreAuthorize(READ)
    public ResponseEntity<LeadReportsDTO> getReports() {
        return ResponseEntity.ok(leadService.getReports());
    }

    @GetMapping("/meta")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> getMeta() {
        return ResponseEntity.ok(leadService.getMeta());
    }

    @GetMapping("/assignable-users")
    @PreAuthorize(READ)
    public ResponseEntity<List<UserSummaryDTO>> getAssignableUsers() {
        return ResponseEntity.ok(leadService.getAssignableUsers());
    }

    // =====================================================================
    // CRUD
    // =====================================================================

    @GetMapping("/{id}")
    @PreAuthorize(READ)
    public ResponseEntity<Lead> getLeadById(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getLeadWithStage(id));
    }

    /** Who added this lead — name + employee code/designation (resolved for field-portal leads). */
    @GetMapping("/{id}/created-by")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> getLeadCreator(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getLeadCreator(id));
    }

    /** Admin only: change who the lead is credited to ("Lead by") — body {userId}. */
    @PutMapping("/{id}/created-by")
    @PreAuthorize("hasAuthority('ROLE_ADMIN')")
    public ResponseEntity<Map<String, Object>> changeLeadCreator(@PathVariable Long id, @RequestBody Map<String, Long> body) {
        Long userId = body.get("userId");
        if (userId == null) throw new IllegalArgumentException("userId is required");
        leadService.changeLeadCreator(id, userId, currentUserService.getCurrentUser());
        return ResponseEntity.ok(leadService.getLeadCreator(id));
    }

    @GetMapping("/{id}/lead-manager")
    @PreAuthorize(READ)
    public ResponseEntity<Map<String, Object>> leadManager(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getLeadManagerInfo(id));
    }

    /** Add a lead manager (several allowed) — body {userId}. Done from the task assign screens. */
    @PutMapping("/{id}/lead-manager")
    @PreAuthorize("hasAuthority('ROLE_ADMIN') or hasAuthority('TASK_ASSIGN') or hasAuthority('ASSIGNMENT_WRITE') or @leadAccessService.can('TEAM')")
    public ResponseEntity<Map<String, Object>> addLeadManager(@PathVariable Long id, @RequestBody Map<String, Long> body) {
        leadService.assignLeadManager(id, body.get("userId"), true, currentUserService.getCurrentUser());
        return ResponseEntity.ok(leadService.getLeadManagerInfo(id));
    }

    @DeleteMapping("/{id}/lead-manager/{userId}")
    @PreAuthorize("hasAuthority('ROLE_ADMIN') or @leadAccessService.can('TEAM')")
    public ResponseEntity<Map<String, Object>> removeLeadManager(@PathVariable Long id, @PathVariable Long userId) {
        leadService.assignLeadManager(id, userId, false, currentUserService.getCurrentUser());
        return ResponseEntity.ok(leadService.getLeadManagerInfo(id));
    }

    @PostMapping
    @PreAuthorize(WRITE)
    public ResponseEntity<Lead> createLead(@RequestBody Lead lead) {
        return ResponseEntity.ok(leadService.createLead(lead, currentUserService.getCurrentUser()));
    }

    @PutMapping("/{id}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Lead> updateLead(@PathVariable Long id, @RequestBody Lead lead) {
        return ResponseEntity.ok(leadService.updateLead(id, lead, currentUserService.getCurrentUser()));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(DELETE)
    public ResponseEntity<Void> deleteLead(@PathVariable Long id, @RequestBody(required = false) java.util.Map<String, String> body) {
        leadService.deleteLead(id, body == null ? null : body.get("reason"), currentUserService.getCurrentUser());
        return ResponseEntity.ok().build();
    }

    // =====================================================================
    // Status / stage / assignment
    // =====================================================================

    @PutMapping("/{id}/status")
    @PreAuthorize(WRITE)
    public ResponseEntity<Lead> updateLeadStatus(@PathVariable Long id, @RequestParam String status,
            @RequestParam(required = false) String remarks) {
        return ResponseEntity.ok(
                leadService.updateLeadStatus(id, status, remarks, currentUserService.getCurrentUser()));
    }

    /** Park under Later Follow-ups, or change the date / reason: body {followUpDate, reason}. */
    @PutMapping("/{id}/later")
    @PreAuthorize(WRITE)
    public ResponseEntity<Lead> moveToLater(@PathVariable Long id, @RequestBody java.util.Map<String, String> body) {
        String date = body.get("followUpDate");
        return ResponseEntity.ok(leadService.moveToLater(id,
                date == null || date.isBlank() ? null : java.time.LocalDate.parse(date),
                body.get("reason"), currentUserService.getCurrentUser()));
    }

    @DeleteMapping("/{id}/later")
    @PreAuthorize(WRITE)
    public ResponseEntity<Lead> backFromLater(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.backFromLater(id, currentUserService.getCurrentUser()));
    }

    @PutMapping("/{id}/stage")
    @PreAuthorize(WRITE)
    public ResponseEntity<Lead> updateLeadStage(@PathVariable Long id, @RequestParam String stage) {
        return ResponseEntity.ok(
                leadService.updateLeadStage(id, stage, currentUserService.getCurrentUser()));
    }

    @PostMapping("/{id}/assignments")
    @PreAuthorize(ASSIGN)
    public ResponseEntity<Lead> assignLead(@PathVariable Long id, @RequestBody Map<String, Object> payload) {
        Long userId = Long.valueOf(payload.get("userId").toString());
        String role = payload.get("role").toString();
        return ResponseEntity.ok(
                leadService.assignLead(id, userId, role, currentUserService.getCurrentUser()));
    }

    /** Body: { "Sales Executive": 12, "Designer": 7, ... } — every changed role, saved atomically. */
    @PutMapping("/{id}/team")
    @PreAuthorize(ASSIGN)
    public ResponseEntity<Map<String, Object>> assignTeam(@PathVariable Long id, @RequestBody Map<String, Long> roles) {
        leadService.assignTeam(id, roles, currentUserService.getCurrentUser());
        return ResponseEntity.ok(Map.of("success", true));
    }

    @GetMapping("/{id}/assignments")
    @PreAuthorize(READ)
    public ResponseEntity<List<LeadAssignment>> getAssignments(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getAssignments(id));
    }

    /** Who set the map location and when. */
    @GetMapping("/{id}/location")
    @PreAuthorize(READ)
    public ResponseEntity<java.util.Map<String, Object>> location(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.locationStamp(id));
    }

    /** Save the phone's GPS position as the lead's map pin: {latitude, longitude}. */
    @PutMapping("/{id}/location")
    @PreAuthorize(WRITE)
    public ResponseEntity<java.util.Map<String, Object>> setLocation(@PathVariable Long id,
            @RequestBody java.util.Map<String, Double> body) {
        leadService.setMapPin(id, body.get("latitude"), body.get("longitude"), currentUserService.getCurrentUser());
        return ResponseEntity.ok(leadService.locationStamp(id));
    }

    @PutMapping("/{id}/referral")
    @PreAuthorize(WRITE)
    public ResponseEntity<Lead> updateReferral(@PathVariable Long id,
            @RequestBody LeadReferralRequest req) {
        return ResponseEntity.ok(
                leadService.updateReferral(id, req, currentUserService.getCurrentUser()));
    }

    // =====================================================================
    // Follow-ups
    // =====================================================================

    @GetMapping("/{id}/follow-ups")
    @PreAuthorize(READ)
    public ResponseEntity<List<LeadFollowup>> getFollowups(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getFollowups(id));
    }

    @PostMapping("/{id}/follow-ups")
    @PreAuthorize(WRITE)
    public ResponseEntity<LeadFollowup> addFollowup(@PathVariable Long id,
            @RequestBody LeadFollowup followup) {
        return ResponseEntity.ok(
                leadService.addFollowup(id, followup, currentUserService.getCurrentUser()));
    }

    // =====================================================================
    // Communications
    // =====================================================================

    @GetMapping("/{id}/communications")
    @PreAuthorize(READ)
    public ResponseEntity<List<LeadCommunication>> getCommunications(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getCommunications(id));
    }

    @PostMapping("/{id}/communications")
    @PreAuthorize(WRITE)
    public ResponseEntity<LeadCommunication> addCommunication(@PathVariable Long id,
            @RequestBody LeadCommunication communication) {
        return ResponseEntity.ok(
                leadService.addCommunication(id, communication, currentUserService.getCurrentUser()));
    }

    // =====================================================================
    // Notes
    // =====================================================================

    @GetMapping("/{id}/notes")
    @PreAuthorize(READ)
    public ResponseEntity<List<LeadNote>> getNotes(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getNotes(id));
    }

    @PostMapping("/{id}/notes")
    @PreAuthorize(WRITE)
    public ResponseEntity<LeadNote> addNote(@PathVariable Long id,
            @RequestBody Map<String, String> payload) {
        return ResponseEntity.ok(
                leadService.addNote(id, payload.get("content"), currentUserService.getCurrentUser()));
    }

    @DeleteMapping("/{id}/notes/{noteId}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Void> deleteNote(@PathVariable Long id, @PathVariable Long noteId) {
        leadService.deleteNote(id, noteId, currentUserService.getCurrentUser());
        return ResponseEntity.ok().build();
    }

    // =====================================================================
    // Documents
    // =====================================================================

    @GetMapping("/{id}/documents")
    @PreAuthorize(READ)
    public ResponseEntity<List<LeadDocument>> getDocuments(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getDocuments(id));
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.arudra.crm.service.LeadFieldPhotoService leadFieldPhotoService;

    @org.springframework.beans.factory.annotation.Autowired
    private com.arudra.crm.service.LeadAccessService leadAccessService;

    /** Which lead actions the signed-in user may take on this lead. */
    @GetMapping("/{id}/my-access")
    @PreAuthorize(READ)
    public ResponseEntity<java.util.Map<String, Boolean>> myAccess(@PathVariable Long id) {
        return ResponseEntity.ok(leadAccessService.accessTo(id));
    }

    /** Site-visit, task-form and task photos the field team captured for this lead. */
    @GetMapping("/{id}/field-photos")
    @PreAuthorize(READ)
    public ResponseEntity<List<java.util.Map<String, Object>>> getFieldPhotos(@PathVariable Long id) {
        return ResponseEntity.ok(leadFieldPhotoService.list(id));
    }

    @PostMapping("/{id}/documents")
    @PreAuthorize(WRITE)
    public ResponseEntity<LeadDocument> addDocument(@PathVariable Long id,
            @RequestBody LeadDocument document) {
        return ResponseEntity.ok(
                leadService.addDocument(id, document, currentUserService.getCurrentUser()));
    }

    /** Edit a lead document: {fileName?, documentType?, description?, fileUrl?}. */
    @PutMapping("/{id}/documents/{documentId}")
    @PreAuthorize(WRITE)
    public ResponseEntity<LeadDocument> updateDocument(@PathVariable Long id, @PathVariable Long documentId,
            @RequestBody java.util.Map<String, String> body) {
        return ResponseEntity.ok(leadService.updateDocument(id, documentId, body, currentUserService.getCurrentUser()));
    }

    @DeleteMapping("/{id}/documents/{documentId}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Void> deleteDocument(@PathVariable Long id, @PathVariable Long documentId) {
        leadService.deleteDocument(id, documentId, currentUserService.getCurrentUser());
        return ResponseEntity.ok().build();
    }

    // =====================================================================
    // Tasks
    // =====================================================================

    @GetMapping("/{id}/tasks")
    @PreAuthorize(READ)
    public ResponseEntity<List<LeadReminder>> getTasks(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getTasks(id));
    }

    @PostMapping("/{id}/tasks")
    @PreAuthorize(WRITE)
    public ResponseEntity<LeadReminder> addTask(@PathVariable Long id, @RequestBody LeadReminder task) {
        return ResponseEntity.ok(leadService.addTask(id, task, currentUserService.getCurrentUser()));
    }

    @PutMapping("/{id}/tasks/{taskId}/status")
    @PreAuthorize(WRITE)
    public ResponseEntity<LeadReminder> updateTaskStatus(@PathVariable Long id,
            @PathVariable Long taskId, @RequestParam String status) {
        return ResponseEntity.ok(
                leadService.updateTaskStatus(id, taskId, status, currentUserService.getCurrentUser()));
    }

    @PutMapping("/{id}/tasks/{taskId}")
    @PreAuthorize(WRITE)
    public ResponseEntity<LeadReminder> updateTask(@PathVariable Long id,
            @PathVariable Long taskId, @RequestBody LeadReminder task) {
        return ResponseEntity.ok(
                leadService.updateTask(id, taskId, task, currentUserService.getCurrentUser()));
    }

    @DeleteMapping("/{id}/tasks/{taskId}")
    @PreAuthorize(WRITE)
    public ResponseEntity<Void> deleteTask(@PathVariable Long id, @PathVariable Long taskId) {
        leadService.deleteTask(id, taskId, currentUserService.getCurrentUser());
        return ResponseEntity.noContent().build();
    }

    // =====================================================================
    // Linked modules
    // =====================================================================

    @GetMapping("/{id}/site-visits")
    @PreAuthorize(READ)
    public ResponseEntity<List<SiteVisit>> getSiteVisits(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getSiteVisits(id));
    }

    @PostMapping("/{id}/site-visits")
    @PreAuthorize(WRITE)
    public ResponseEntity<SiteVisit> scheduleSiteVisit(@PathVariable Long id,
            @RequestBody SiteVisit visit) {
        return ResponseEntity.ok(
                leadService.scheduleSiteVisit(id, visit, currentUserService.getCurrentUser()));
    }

    @GetMapping("/{id}/measurements")
    @PreAuthorize(READ)
    public ResponseEntity<List<Measurement>> getMeasurements(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getMeasurements(id));
    }

    @GetMapping("/{id}/boqs")
    @PreAuthorize(READ)
    public ResponseEntity<List<Boq>> getBoqs(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getBoqs(id));
    }

    @GetMapping("/{id}/quotations")
    @PreAuthorize(READ)
    public ResponseEntity<List<Quotation>> getQuotations(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getQuotations(id));
    }

    @GetMapping("/{id}/projects")
    @PreAuthorize(READ)
    public ResponseEntity<List<Project>> getProjects(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getProjects(id));
    }

    // =====================================================================
    // Activity / history
    // =====================================================================

    @GetMapping("/{id}/activities")
    @PreAuthorize(READ)
    public ResponseEntity<List<LeadActivity>> getActivities(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getActivities(id));
    }

    @GetMapping("/{id}/status-history")
    @PreAuthorize(READ)
    public ResponseEntity<List<LeadStatusHistory>> getStatusHistory(@PathVariable Long id) {
        return ResponseEntity.ok(leadService.getStatusHistory(id));
    }

    // =====================================================================
    // Conversion / lost
    // =====================================================================

    /** Legacy endpoint: converts to customer only. Kept for backward compatibility. */
    @PostMapping("/{id}/convert")
    @PreAuthorize(CONVERT)
    public ResponseEntity<Customer> convertLeadToCustomer(@PathVariable Long id) {
        return ResponseEntity.ok(
                leadService.convertLeadToCustomer(id, currentUserService.getCurrentUser()));
    }

    /** Full conversion: creates the customer and relinks all lead history. A Project is only ever
     * created later, once a quotation for this lead is approved. */
    @PostMapping("/{id}/convert-full")
    @PreAuthorize(CONVERT)
    public ResponseEntity<LeadConversionResultDTO> convertLeadFull(@PathVariable Long id,
            @RequestBody(required = false) LeadConversionRequest request) {
        return ResponseEntity.ok(
                leadService.convertLead(id, request, currentUserService.getCurrentUser()));
    }

    @PostMapping("/{id}/lost")
    @PreAuthorize(WRITE)
    public ResponseEntity<Lead> markLeadAsLost(@PathVariable Long id,
            @RequestBody Map<String, String> payload) {
        return ResponseEntity.ok(leadService.markAsLost(id, payload.get("reason"),
                payload.get("competitor"), payload.get("feedback"),
                parseDate(payload.get("winBackDate")), payload.get("winBackNote"),
                currentUserService.getCurrentUser()));
    }

    /** Plan (or change / clear, with no date) when to try a lost lead again. */
    @PostMapping("/{id}/win-back")
    @PreAuthorize(WRITE)
    public ResponseEntity<Lead> scheduleWinBack(@PathVariable Long id, @RequestBody Map<String, String> payload) {
        return ResponseEntity.ok(leadService.scheduleWinBack(id, parseDate(payload.get("date")),
                payload.get("note"), currentUserService.getCurrentUser()));
    }

    /** Bring a lost lead back into the pipeline. */
    @PostMapping("/{id}/reopen")
    @PreAuthorize(WRITE)
    public ResponseEntity<Lead> reopenLead(@PathVariable Long id, @RequestBody Map<String, String> payload) {
        String assignee = payload.get("assigneeId");
        return ResponseEntity.ok(leadService.reopenLead(id, payload.get("status"), payload.get("remarks"),
                assignee == null || assignee.isBlank() ? null : Long.valueOf(assignee),
                parseDate(payload.get("followUpDate")), currentUserService.getCurrentUser()));
    }

    /** Undo a lead's conversion to a project and move it back to its earlier status. */
    @PostMapping("/{id}/undo-conversion")
    @PreAuthorize(WRITE)
    public ResponseEntity<Lead> undoConversion(@PathVariable Long id, @RequestBody Map<String, String> payload) {
        return ResponseEntity.ok(leadService.undoConversion(id, payload.get("remarks"), currentUserService.getCurrentUser()));
    }

    private static java.time.LocalDate parseDate(String value) {
        return value == null || value.isBlank() ? null : java.time.LocalDate.parse(value);
    }
}
