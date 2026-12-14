package com.arudra.crm.service;

import com.arudra.crm.dto.lead.*;
import com.arudra.crm.entity.*;
import com.arudra.crm.exception.ResourceNotFoundException;
import com.arudra.crm.repository.*;
import com.arudra.crm.util.LeadWorkflow;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.format.DateTimeFormatter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class LeadService {

    private static final Set<String> SORTABLE_FIELDS = Set.of(
            "id", "leadNumber", "name", "status", "stage", "priority", "leadTemperature",
            "estimatedBudget", "nextFollowUpDate", "lastContactAt", "createdAt", "city");

    /** Pipeline board columns → the statuses they aggregate. */
    /** Pipeline board columns — the same journey stages as the Leads page cards, in order. */
    private static final Map<String, String> BOARD_COLUMNS = new LinkedHashMap<>();

    static {
        BOARD_COLUMNS.put(LeadSpecification.STAGE_REQUIREMENT, "New");
        BOARD_COLUMNS.put(LeadSpecification.STAGE_COLLECTED, "Requirement Collected");
        BOARD_COLUMNS.put(LeadSpecification.STAGE_QUOTE, "Quote Building");
        BOARD_COLUMNS.put(LeadSpecification.STAGE_LATER, "Later Follow-ups");
        BOARD_COLUMNS.put(LeadSpecification.STAGE_PROJECT, "Active Projects");
        BOARD_COLUMNS.put(LeadSpecification.STAGE_COMPLETED, "Project Completed");
        BOARD_COLUMNS.put("LOST", "Lost");
    }

    /** Probability weights per open status for the revenue forecast. */
    private static final Map<String, Double> FORECAST_WEIGHTS = Map.ofEntries(
            Map.entry("New", 0.05), Map.entry("Contacted", 0.10), Map.entry("Follow-up", 0.15),
            Map.entry("Interested", 0.25), Map.entry("Site Visit Scheduled", 0.30),
            Map.entry("Site Visit Completed", 0.35), Map.entry("Measurement Scheduled", 0.40),
            Map.entry("Measurement Completed", 0.45), Map.entry("Quotation Preparing", 0.50),
            Map.entry("Quotation Sent", 0.55), Map.entry("Quotation Revised", 0.60),
            Map.entry("Quotation Rejected", 0.20), Map.entry("Negotiation", 0.70),
            Map.entry("Quotation Approved", 0.85), Map.entry("On Hold", 0.10));

    @Autowired private LeadRepository leadRepository;
    @Autowired private TeamSummaryService teamSummaryService;
    @Autowired private TimelineService timelineService;
    @Autowired private org.springframework.context.ApplicationEventPublisher eventPublisher;
    @Autowired private CustomerRepository customerRepository;
    @Autowired private ProjectRepository projectRepository;
    @Autowired @org.springframework.context.annotation.Lazy private ProjectService projectService;
    @Autowired private UserRepository userRepository;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private LeadActivityRepository leadActivityRepository;
    @Autowired private LeadAssignmentRepository leadAssignmentRepository;
    @Autowired private LeadFollowupRepository leadFollowupRepository;
    @Autowired private LeadStatusHistoryRepository leadStatusHistoryRepository;
    @Autowired private LeadCommunicationRepository leadCommunicationRepository;
    @Autowired private LeadNoteRepository leadNoteRepository;
    @Autowired private LeadDocumentRepository leadDocumentRepository;
    @Autowired private LeadReminderRepository leadReminderRepository;
    @Autowired private SiteVisitRepository siteVisitRepository;
    @Autowired private SiteVisitService siteVisitService;
    @Autowired private MeasurementRepository measurementRepository;
    @Autowired private QuotationRepository quotationRepository;
    @Autowired private BoqRepository boqRepository;
    @Autowired private NotificationService notificationService;
    @Autowired private WorkflowTriggerService workflowTriggerService;

    // =====================================================================
    // Query / list
    // =====================================================================

    @Transactional(readOnly = true)
    public java.util.Map<String, Object> locationStamp(Long id) {
        Lead lead = getLeadById(id);
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("setAt", lead.getLocationSetAt());
        m.put("setBy", lead.getLocationSetBy() == null ? null : userRepository.findByEmail(lead.getLocationSetBy())
                .map(User::getName).orElse(null));
        return m;
    }

    @Transactional
    public void setMapPin(Long id, Double latitude, Double longitude, User user) {
        if (latitude == null || longitude == null || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
            throw new IllegalArgumentException("A valid latitude and longitude are required");
        }
        Lead lead = getLeadById(id);
        lead.setGoogleMapLocation(String.format(java.util.Locale.ROOT,
                "https://www.google.com/maps?q=%.6f,%.6f", latitude, longitude));
        leadRepository.save(lead);
        logActivity(lead, "UPDATED", "GPS location set by " + (user != null ? user.getName() : "system"), user);
    }

    public Page<Lead> getLeads(String search, String status, String stage, String source,
            String leadType, String priority, String temperature, String city,
            Long assignedEmployeeId, Boolean isConverted,
            BigDecimal budgetMin, BigDecimal budgetMax,
            LocalDate dateFrom, LocalDate dateTo, Boolean followUpDue,
            String enquiryType, String category, List<String> categoryIn, List<String> categoryNotIn,
            String product, String service, Boolean hideLost, String journeyStage, Boolean noGpsPin,
            String sortBy, String sortDir, int page, int size) {

        String sortField = (sortBy != null && SORTABLE_FIELDS.contains(sortBy)) ? sortBy : "id";
        Sort sort = "asc".equalsIgnoreCase(sortDir) ? Sort.by(sortField).ascending()
                : Sort.by(sortField).descending();
        // Later Follow-ups reads as a call list: the most overdue date first.
        if (LeadSpecification.STAGE_LATER.equals(journeyStage)) {
            sort = Sort.by("nextFollowUpDate").ascending().and(Sort.by("id").descending());
        }
        PageRequest pageRequest = PageRequest.of(page, Math.min(size, 200), sort);

        Specification<Lead> spec = Specification.where(LeadSpecification.notDeleted())
                .and(LeadSpecification.isConverted(isConverted))
                .and(LeadSpecification.hasStatus(status))
                .and(LeadSpecification.hasStage(stage))
                .and(LeadSpecification.hasSource(source))
                .and(LeadSpecification.hasType(leadType))
                .and(LeadSpecification.hasPriority(priority))
                .and(LeadSpecification.hasTemperature(temperature))
                .and(LeadSpecification.hasCity(city))
                .and(LeadSpecification.hasAssignedEmployee(assignedEmployeeId))
                .and(LeadSpecification.budgetBetween(budgetMin, budgetMax))
                .and(LeadSpecification.createdBetween(dateFrom, dateTo))
                .and(LeadSpecification.followUpDue(followUpDue))
                .and(LeadSpecification.hasEnquiryType(enquiryType))
                .and(LeadSpecification.hasCategory(category))
                .and(LeadSpecification.categoryIn(categoryIn))
                .and(LeadSpecification.hideLost(hideLost))
                .and(LeadSpecification.journeyStage(journeyStage))
                .and(LeadSpecification.categoryNotIn(categoryNotIn))
                .and(LeadSpecification.noGpsPin(noGpsPin))
                .and(LeadSpecification.listContains("requirementProduct", product))
                .and(LeadSpecification.listContains("requirementService", service))
                .and(LeadSpecification.matchesSearch(search));

        Page<Lead> result = leadRepository.findAll(spec, pageRequest);
        fillJourneyStages(result.getContent());
        teamSummaryService.attachToLeads(result.getContent());
        if (!result.getContent().isEmpty()) {
            Map<Long, Map<String, Object>> latest = timelineService.latestForLeads(
                    result.getContent().stream().map(Lead::getId).toList());
            result.getContent().forEach(l -> l.setLastActivity(latest.get(l.getId())));
        }
        return result;
    }

    /** Tags each lead with its journey stage — the same rule as the stage cards, one query per stage. */
    private void fillJourneyStages(List<Lead> leads) {
        if (leads.isEmpty()) return;
        Map<Long, Lead> byId = new HashMap<>();
        leads.forEach(l -> byId.put(l.getId(), l));
        for (String stage : LeadSpecification.JOURNEY_STAGES) {
            leadRepository.findAll(Specification.where(LeadSpecification.idIn(byId.keySet()))
                    .and(LeadSpecification.journeyStage(stage)))
                    .forEach(l -> byId.get(l.getId()).setJourneyStage(stage));
        }
        // Quote approved but not converted yet → "Approved – convert to project" badge.
        List<Long> quoting = leads.stream()
                .filter(l -> LeadSpecification.STAGE_QUOTE.equals(l.getJourneyStage())).map(Lead::getId).toList();
        if (!quoting.isEmpty()) {
            leadRepository.findAll(Specification.where(LeadSpecification.idIn(quoting))
                    .and(LeadSpecification.hasApprovedQuote()))
                    .forEach(l -> byId.get(l.getId()).setQuoteApproved(true));
        }
    }

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    /**
     * Lead count per requirement category, optionally narrowed to one stage card (a journey stage,
     * LOST included; {@code status=Lost} is the legacy spelling). With none, Lost leads are left out —
     * the working-list default.
     */
    public List<Map<String, Object>> getCategoryCounts(String journeyStage, String status) {
        String stage = "lost".equalsIgnoreCase(status) ? LeadSpecification.STAGE_LOST : journeyStage;
        boolean anyStage = stage == null || stage.isBlank();
        Specification<Lead> spec = Specification.where(LeadSpecification.notDeleted())
                .and(anyStage ? LeadSpecification.hideLost(true) : LeadSpecification.journeyStage(stage));
        var cb = entityManager.getCriteriaBuilder();
        var cq = cb.createQuery(Object[].class);
        var root = cq.from(Lead.class);
        cq.multiselect(root.get("requirementCategory"), cb.count(root))
                .where(spec.toPredicate(root, cq, cb))
                .groupBy(root.get("requirementCategory"));
        return tallyCategories(entityManager.createQuery(cq).getResultList());
    }

    private List<Map<String, Object>> tallyCategories(List<Object[]> rows) {
        // A lead may name several categories ("Curtains, Blinds") — count it under each one.
        Map<String, Long> counts = new java.util.LinkedHashMap<>();
        for (Object[] row : rows) {
            long n = ((Number) row[1]).longValue();
            String raw = (String) row[0];
            if (raw == null || raw.isBlank()) { counts.merge(null, n, Long::sum); continue; }
            for (String c : raw.split(",")) {
                if (!c.isBlank()) counts.merge(c.trim(), n, Long::sum);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        counts.forEach((category, count) -> {
            Map<String, Object> m = new HashMap<>();
            m.put("category", category);
            m.put("count", count);
            out.add(m);
        });
        return out;
    }

    /** The lead page's read: the lead plus its journey stage (same rule as the list and stage cards). */
    public Lead getLeadWithStage(Long id) {
        Lead lead = getLeadById(id);
        fillJourneyStages(List.of(lead));
        return lead;
    }

    public Lead getLeadById(Long id) {
        Lead lead = leadRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Lead not found with id: " + id));
        if (Boolean.TRUE.equals(lead.getIsDeleted())) {
            throw new ResourceNotFoundException("Lead not found with id: " + id);
        }
        return lead;
    }

    // =====================================================================
    // Kanban board
    // =====================================================================

    public List<LeadBoardColumnDTO> getBoard(Long assignedEmployeeId) {
        Specification<Lead> spec = Specification.where(LeadSpecification.notDeleted())
                .and(LeadSpecification.hasAssignedEmployee(assignedEmployeeId));
        List<Lead> leads = leadRepository.findAll(spec,
                PageRequest.of(0, 500, Sort.by("id").descending())).getContent();

        fillJourneyStages(leads);

        Map<String, LeadBoardColumnDTO> columns = new LinkedHashMap<>();
        BOARD_COLUMNS.forEach((stage, label) -> {
            LeadBoardColumnDTO dto = new LeadBoardColumnDTO();
            dto.setKey(label);
            columns.put(stage, dto);
        });

        for (Lead lead : leads) {
            LeadBoardColumnDTO dto = columns.getOrDefault(lead.getJourneyStage(),
                    columns.get(LeadSpecification.STAGE_REQUIREMENT));
            dto.getLeads().add(LeadCardDTO.from(lead));
            dto.setCount(dto.getCount() + 1);
            if (lead.getEstimatedBudget() != null) {
                dto.setTotalValue(dto.getTotalValue().add(lead.getEstimatedBudget()));
            }
        }
        columns.get(LeadSpecification.STAGE_LATER).getLeads().sort(Comparator.comparing(
                LeadCardDTO::getNextFollowUpDate, Comparator.nullsLast(Comparator.naturalOrder())));
        return new ArrayList<>(columns.values());
    }

    // =====================================================================
    // Dashboard
    // =====================================================================

    public LeadDashboardDTO getDashboard() {
        LocalDate today = LocalDate.now();
        LocalDateTime startOfToday = today.atStartOfDay();
        LocalDateTime startOfWeek = today.with(DayOfWeek.MONDAY).atStartOfDay();
        LocalDateTime startOfMonth = today.withDayOfMonth(1).atStartOfDay();
        LocalDateTime now = LocalDateTime.now();

        LeadDashboardDTO dto = new LeadDashboardDTO();
        dto.setTotalLeads(leadRepository.countByIsDeletedFalse());
        dto.setTodayLeads(leadRepository.countByIsDeletedFalseAndCreatedAtBetween(startOfToday, now));
        dto.setWeekLeads(leadRepository.countByIsDeletedFalseAndCreatedAtBetween(startOfWeek, now));
        dto.setMonthLeads(leadRepository.countByIsDeletedFalseAndCreatedAtBetween(startOfMonth, now));
        dto.setHotLeads(leadRepository.countByIsDeletedFalseAndLeadTemperatureIgnoreCaseAndIsConvertedFalse("Hot"));
        dto.setWarmLeads(leadRepository.countByIsDeletedFalseAndLeadTemperatureIgnoreCaseAndIsConvertedFalse("Warm"));
        dto.setColdLeads(leadRepository.countByIsDeletedFalseAndLeadTemperatureIgnoreCaseAndIsConvertedFalse("Cold"));
        dto.setConvertedLeads(leadRepository.countByIsDeletedFalseAndIsConvertedTrue());
        dto.setTodaysFollowups(leadRepository.countByIsDeletedFalseAndNextFollowUpDateAndIsConvertedFalse(today));
        dto.setPendingFollowups(leadRepository
                .countByIsDeletedFalseAndNextFollowUpDateBeforeAndIsConvertedFalseAndStatusNotIn(
                        today, LeadWorkflow.CLOSED_STATUSES));
        dto.setTodaySiteVisits(siteVisitRepository.countByScheduledDateAndLeadIsNotNullAndIsDeletedFalse(today));
        dto.setTodayMeasurements(measurementRepository.countByMeasurementDateAndLeadIsNotNull(today));
        dto.setQuotationPending(leadRepository
                .countByIsDeletedFalseAndStatusIn(LeadWorkflow.QUOTATION_PENDING_STATUSES));

        // per-stage tiles
        dto.setNewLeads(leadRepository.countByIsDeletedFalseAndStatusIgnoreCase("New"));
        dto.setContactedLeads(leadRepository.countByIsDeletedFalseAndStatusIgnoreCase("Contacted"));
        dto.setInterestedLeads(leadRepository.countByIsDeletedFalseAndStatusIgnoreCase("Interested"));

        // journey-stage cards — the same rule as the list's journeyStage filter
        Map<String, Long> journey = new LinkedHashMap<>();
        for (String stage : LeadSpecification.JOURNEY_STAGES) {
            journey.put(stage, leadRepository.count(Specification.where(LeadSpecification.notDeleted())
                    .and(LeadSpecification.journeyStage(stage))));
        }
        dto.setJourneyStages(journey);
        dto.setLostLeads(journey.get(LeadSpecification.STAGE_LOST)); // marked Lost or project cancelled

        // legacy keys
        dto.setQualifiedLeads(leadRepository.countByIsDeletedFalseAndStatusIn(
                List.of("Interested", "Negotiation", "Quotation Approved", "Project Confirmed")));
        dto.setWonLeads(dto.getConvertedLeads());
        dto.setConversionRate(formatRate(dto.getConvertedLeads(), dto.getTotalLeads()));
        return dto;
    }

    private String formatRate(long part, long total) {
        if (total == 0) return "0%";
        return BigDecimal.valueOf(part * 100.0 / total).setScale(1, RoundingMode.HALF_UP) + "%";
    }

    /**
     * Time-boxed lead stats: for leads entered (created) within [from, to], how many of that cohort
     * converted or were lost, and the conversion rate. Powers the Leads page's time-frame partitions
     * (Today / This Week / This Month / This Year / All Time / custom range).
     */
    public Map<String, Object> getPeriodStats(LocalDateTime from, LocalDateTime to) {
        long entered = leadRepository.countByIsDeletedFalseAndCreatedAtBetween(from, to);
        long converted = leadRepository.countByIsDeletedFalseAndCreatedAtBetweenAndIsConvertedTrue(from, to);
        long lost = leadRepository.countByIsDeletedFalseAndCreatedAtBetweenAndStatusIgnoreCase(from, to, "Lost");
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("entered", entered);
        m.put("converted", converted);
        m.put("lost", lost);
        m.put("inProgress", Math.max(0, entered - converted - lost));
        m.put("conversionRate", formatRate(converted, entered));
        m.put("conversionRatePercent", entered == 0 ? 0.0
                : BigDecimal.valueOf(converted * 100.0 / entered).setScale(1, RoundingMode.HALF_UP).doubleValue());
        return m;
    }

    // =====================================================================
    // Create / update
    // =====================================================================

    @Transactional
    public Lead createLead(Lead lead, User currentUser) {
        if (lead.getStatus() == null || lead.getStatus().isBlank()) {
            lead.setStatus("New");
        }
        if (lead.getStage() == null || lead.getStage().isBlank()) {
            lead.setStage(LeadWorkflow.stageForStatus(lead.getStatus(), null));
        }
        if (lead.getLeadTemperature() == null || lead.getLeadTemperature().isBlank()) {
            lead.setLeadTemperature("Warm");
        }
        if (lead.getLeadNumber() == null || lead.getLeadNumber().isBlank()) {
            lead.setLeadNumber(nextLeadNumber());
        }

        Lead savedLead = leadRepository.save(lead);
        logActivity(savedLead, "CREATED", "Lead " + savedLead.getLeadNumber() + " created.", currentUser);

        // Surface every new lead to admins (e.g. a field employee submitting one from the portal).
        notificationService.dispatchToAdmins("New Lead",
                savedLead.getName() + " (" + savedLead.getLeadNumber() + ")"
                        + (currentUser != null ? " added by " + currentUser.getName() : ""),
                "LEAD", "/leads/" + savedLead.getId(),
                currentUser != null ? currentUser.getId() : null);

        if (savedLead.getAssignedSalesExecutive() != null) {
            assignLead(savedLead.getId(), savedLead.getAssignedSalesExecutive().getId(),
                    "Sales Executive", currentUser);
        }

        // Kick off the automatic lead workflow (generates the first "Review New Lead" task).
        workflowTriggerService.onLeadCreated(savedLead);
        return savedLead;
    }

    /**
     * Generates sequential numbers in the LEAD-000001 format. Falls back to a
     * timestamp suffix if the latest number cannot be parsed (e.g. legacy "L-..."
     * numbers only).
     */
    private synchronized String nextLeadNumber() {
        List<String> latest = leadRepository.findLatestLeadNumbers(PageRequest.of(0, 1));
        long next = 1;
        if (!latest.isEmpty()) {
            try {
                next = Long.parseLong(latest.get(0).substring("LEAD-".length())) + 1;
            } catch (NumberFormatException e) {
                return "LEAD-" + System.currentTimeMillis();
            }
        }
        return String.format("LEAD-%06d", next);
    }

    @Transactional
    public Lead updateLead(Long id, Lead d, User currentUser) {
        Lead lead = getLeadById(id);
        String requirementBefore = requirementSnapshot(lead);

        // Basic
        lead.setName(d.getName());
        lead.setLeadType(d.getLeadType());
        lead.setLeadSource(d.getLeadSource());
        lead.setPriority(d.getPriority());
        if (d.getLeadTemperature() != null) lead.setLeadTemperature(d.getLeadTemperature());
        lead.setRating(d.getRating());

        // Customer
        lead.setCompanyName(d.getCompanyName());
        lead.setContactPerson(d.getContactPerson());
        lead.setMobileNumber(d.getMobileNumber());
        lead.setAlternateMobile(d.getAlternateMobile());
        lead.setWhatsappNumber(d.getWhatsappNumber());
        lead.setEmail(d.getEmail());
        lead.setGstNumber(d.getGstNumber());
        lead.setAddress(d.getAddress());
        lead.setCity(d.getCity());
        lead.setDistrict(d.getDistrict());
        lead.setState(d.getState());
        lead.setPincode(d.getPincode());
        lead.setGoogleMapLocation(d.getGoogleMapLocation());

        // Property
        lead.setPropertyType(d.getPropertyType());
        lead.setPropertyName(d.getPropertyName());
        lead.setSiteAddress(d.getSiteAddress());
        lead.setLandmark(d.getLandmark());
        lead.setFloorCount(d.getFloorCount());
        lead.setAreaSqft(d.getAreaSqft());
        lead.setExpectedWorkArea(d.getExpectedWorkArea());
        lead.setCurrentConstructionStage(d.getCurrentConstructionStage());

        // Requirements
        lead.setRequirementCategory(d.getRequirementCategory());
        lead.setRequirementProduct(d.getRequirementProduct());
        lead.setEnquiryType(d.getEnquiryType());
        lead.setRequirementService(d.getRequirementService());
        lead.setRequirementOther(d.getRequirementOther());
        lead.setProjectDescription(d.getProjectDescription());
        lead.setCustomerRequirements(d.getCustomerRequirements());
        lead.setPreferredDesignStyle(d.getPreferredDesignStyle());
        lead.setPreferredMaterial(d.getPreferredMaterial());
        lead.setPreferredColorTheme(d.getPreferredColorTheme());
        lead.setPreferredCompletionDate(d.getPreferredCompletionDate());
        lead.setEstimatedDuration(d.getEstimatedDuration());

        // Scope of work checklist
        lead.setRoomsRequired(d.getRoomsRequired());
        lead.setReqKitchen(d.getReqKitchen());
        lead.setReqWardrobe(d.getReqWardrobe());
        lead.setReqTvUnit(d.getReqTvUnit());
        lead.setReqFalseCeiling(d.getReqFalseCeiling());
        lead.setReqPainting(d.getReqPainting());
        lead.setReqFlooring(d.getReqFlooring());
        lead.setReqElectrical(d.getReqElectrical());
        lead.setReqPlumbing(d.getReqPlumbing());
        lead.setReqWoodFinish(d.getReqWoodFinish());
        lead.setSpecialRequests(d.getSpecialRequests());

        // Budget
        lead.setEstimatedBudget(d.getEstimatedBudget());
        lead.setMinimumBudget(d.getMinimumBudget());
        lead.setMaximumBudget(d.getMaximumBudget());
        lead.setExpectedProjectValue(d.getExpectedProjectValue());
        lead.setPaymentPreference(d.getPaymentPreference());
        lead.setExpectedStartDate(d.getExpectedStartDate());
        lead.setExpectedEndDate(d.getExpectedEndDate());

        // Follow-up (captured on the create form; keep it editable on update too)
        lead.setNextFollowUpDate(d.getNextFollowUpDate());
        lead.setNextFollowUpTime(d.getNextFollowUpDate() != null ? d.getNextFollowUpTime() : null);

        Lead updatedLead = leadRepository.save(lead);
        logActivity(updatedLead, "UPDATED", "Lead details updated.", currentUser);
        // The office filled in / changed what the customer wants → the requirement is collected,
        // so the employee's open Collect Requirement task closes and the next task starts.
        String requirementAfter = requirementSnapshot(updatedLead);
        if (!requirementAfter.equals(requirementBefore) && hasRequirement(updatedLead)) {
            eventPublisher.publishEvent(new com.arudra.crm.event.LeadRequirementCollectedEvent(
                    updatedLead.getId(), currentUser != null ? currentUser.getId() : null, "requirement updated on the lead"));
        }
        return updatedLead;
    }

    /** What the customer wants, flattened — compared before/after an edit to spot requirement work. */
    private static String requirementSnapshot(Lead l) {
        return java.util.Arrays.asList(l.getRequirementCategory(), l.getRequirementProduct(), l.getEnquiryType(),
                l.getRequirementService(), l.getRequirementOther(), l.getProjectDescription(),
                l.getCustomerRequirements(), l.getRoomsRequired(), l.getSpecialRequests(),
                l.getEstimatedBudget(), l.getMinimumBudget(), l.getMaximumBudget(), l.getExpectedProjectValue())
                .toString();
    }

    private static boolean hasRequirement(Lead l) {
        return notBlankText(l.getRequirementCategory()) || notBlankText(l.getRequirementProduct())
                || notBlankText(l.getRequirementService()) || notBlankText(l.getRequirementOther())
                || notBlankText(l.getCustomerRequirements()) || notBlankText(l.getProjectDescription());
    }

    private static boolean notBlankText(Object v) {
        return v != null && !String.valueOf(v).isBlank();
    }

    // =====================================================================
    // Status / stage / assignment
    // =====================================================================

    @Transactional
    public Lead updateLeadStatus(Long id, String newStatus, String remarks, User user) {
        Lead lead = getLeadById(id);
        String oldStatus = lead.getStatus();

        if (oldStatus.equals(newStatus)) return lead;

        lead.setStatus(newStatus);
        lead.setStage(LeadWorkflow.stageForStatus(newStatus, lead.getStage()));
        Lead updatedLead = leadRepository.save(lead);

        LeadStatusHistory history = new LeadStatusHistory();
        history.setLead(updatedLead);
        history.setOldStatus(oldStatus);
        history.setNewStatus(newStatus);
        history.setRemarks(remarks);
        history.setChangedBy(user);
        history.setChangedAt(LocalDateTime.now());
        leadStatusHistoryRepository.save(history);

        logActivity(updatedLead, "STATUS_CHANGED",
                "Status changed from " + oldStatus + " to " + newStatus, user);
        notifyLeadTeam(updatedLead, user, "Lead status updated",
                updatedLead.getLeadNumber() + " (" + updatedLead.getName() + ") moved from "
                        + oldStatus + " to " + newStatus);
        // Moved past the requirement stage → Collect Requirement closes, the visit/quote task starts.
        if (PAST_REQUIREMENT_STATUSES.contains(newStatus)) {
            publishRequirementCollected(updatedLead.getId(), user, "lead moved to " + newStatus);
        }
        return updatedLead;
    }

    private static final Set<String> PARKABLE_STAGES = Set.of(LeadSpecification.STAGE_REQUIREMENT,
            LeadSpecification.STAGE_COLLECTED, LeadSpecification.STAGE_QUOTE, LeadSpecification.STAGE_LATER);

    /** Park an open lead under Later Follow-ups (or change the date / reason of a parked one). */
    @Transactional
    public Lead moveToLater(Long id, LocalDate followUpDate, String reason, User user) {
        Lead lead = getLeadById(id);
        if (followUpDate == null) throw new IllegalArgumentException("Pick the next follow-up date.");
        if (followUpDate.isBefore(LocalDate.now())) {
            throw new IllegalArgumentException("The follow-up date can't be in the past.");
        }
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty()) throw new IllegalArgumentException("Add a short reason.");
        if (why.length() > 255) throw new IllegalArgumentException("Keep the reason under 255 characters.");
        fillJourneyStages(List.of(lead));
        // A converted lead (even customer-only, still listed under New) can't be parked.
        if (Boolean.TRUE.equals(lead.getIsConverted()) || !PARKABLE_STAGES.contains(lead.getJourneyStage())) {
            throw new IllegalStateException("Only an open lead can be moved to Later Follow-ups.");
        }
        boolean already = lead.getLaterSince() != null;
        if (!already) lead.setLaterSince(LocalDateTime.now());
        lead.setLaterReason(why);
        lead.setNextFollowUpDate(followUpDate);
        lead.setNextFollowUpTime(null);
        Lead saved = leadRepository.save(lead);
        logActivity(saved, already ? "LATER_UPDATED" : "MOVED_TO_LATER",
                (already ? "Later follow-up changed: " : "Moved to Later Follow-ups: ") + why
                        + " (follow up on " + followUpDate.format(DateTimeFormatter.ofPattern("d MMM yyyy")) + ")", user);
        saved.setJourneyStage(LeadSpecification.STAGE_LATER);
        return saved;
    }

    /** Back to the working stages; the lead lands wherever its work puts it. */
    @Transactional
    public Lead backFromLater(Long id, User user) {
        Lead lead = getLeadById(id);
        if (lead.getLaterSince() != null) {
            lead.setLaterSince(null);
            lead.setLaterReason(null);
            lead = leadRepository.save(lead);
            logActivity(lead, "BACK_FROM_LATER", "Moved back from Later Follow-ups", user);
        }
        fillJourneyStages(List.of(lead));
        return lead;
    }

    @Transactional
    public Lead updateLeadStage(Long id, String stage, User user) {
        Lead lead = getLeadById(id);
        String oldStage = lead.getStage();
        lead.setStage(stage);
        Lead saved = leadRepository.save(lead);
        logActivity(saved, "STAGE_CHANGED", "Stage changed from " + oldStage + " to " + stage, user);
        if (PAST_REQUIREMENT_STAGES.contains(stage)) {
            publishRequirementCollected(saved.getId(), user, "lead moved to " + stage);
        }
        return saved;
    }

    /** Statuses / stages that mean the requirement stage is over (visit, measurement, quote or later). */
    private static final Set<String> PAST_REQUIREMENT_STATUSES = Set.of(
            "Site Visit Scheduled", "Site Visit Completed", "Measurement Scheduled", "Measurement Completed",
            "Quotation Preparing", "Quotation Sent", "Quotation Revised", "Quotation Rejected",
            "Quotation Approved", "Negotiation", "Project Confirmed", "Project Started");
    private static final Set<String> PAST_REQUIREMENT_STAGES = Set.of(
            "Site Visit", "Measurement", "Quotation", "Negotiation", "Approval", "Project");

    /** Closes the lead's open Collect Requirement task(s) once the transaction commits (no-op if none). */
    private void publishRequirementCollected(Long leadId, User by, String reason) {
        eventPublisher.publishEvent(new com.arudra.crm.event.LeadRequirementCollectedEvent(
                leadId, by != null ? by.getId() : null, reason));
    }

    @Transactional
    public Lead assignLead(Long leadId, Long userId, String role, User assignedBy) {
        Lead lead = getLeadById(leadId);
        applyAssignment(lead, userId, role, assignedBy);
        return lead;
    }

    /**
     * Sets several team roles (role name → user id) in ONE transaction, so the Team card saves
     * all its changes with a single request instead of one write per role on the same lead row.
     */
    @Transactional
    public void assignTeam(Long leadId, Map<String, Long> roles, User assignedBy) {
        Lead lead = getLeadById(leadId);
        for (Map.Entry<String, Long> e : roles.entrySet()) {
            if (e.getValue() != null) applyAssignment(lead, e.getValue(), e.getKey(), assignedBy);
        }
    }

    private void applyAssignment(Lead lead, Long userId, String role, User assignedBy) {
        User userToAssign = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));

        if ("Sales Executive".equals(role)) {
            lead.setAssignedSalesExecutive(userToAssign);
            lead.setAssignedDate(LocalDateTime.now());
            lead.setAssignedBy(assignedBy);
        } else if ("Project Manager".equals(role)) {
            lead.setProjectManager(userToAssign);
        } else if ("Engineer".equals(role)) {
            lead.setAssignedEngineer(userToAssign);
        } else if ("Designer".equals(role)) {
            lead.setAssignedDesigner(userToAssign);
        }

        leadRepository.save(lead);

        LeadAssignment assignment = new LeadAssignment();
        assignment.setLead(lead);
        assignment.setAssignedTo(userToAssign);
        assignment.setAssignedRole(role);
        assignment.setAssignedBy(assignedBy);
        assignment.setAssignedDate(LocalDateTime.now());
        leadAssignmentRepository.save(assignment);

        logActivity(lead, "ASSIGNED", "Assigned " + userToAssign.getName() + " as " + role, assignedBy);
        notificationService.dispatch("Lead assigned to you",
                lead.getLeadNumber() + " (" + lead.getName() + ") was assigned to you as " + role + ".",
                "LEAD", userToAssign.getId(), "/leads/" + lead.getId());
    }

    @Transactional
    public Lead updateReferral(Long id, LeadReferralRequest req, User user) {
        Lead lead = getLeadById(id);
        String type = req.getReferralType();
        lead.setReferralType(type != null && !type.isBlank() ? type : null);

        // Resolve/clear the referrer link so it always matches the chosen type.
        if ("Existing Customer".equals(type) && req.getReferredByCustomerId() != null) {
            lead.setReferredByCustomer(customerRepository.findById(req.getReferredByCustomerId())
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "Customer not found with id: " + req.getReferredByCustomerId())));
        } else {
            lead.setReferredByCustomer(null);
        }
        if ("Employee".equals(type) && req.getReferredByEmployeeId() != null) {
            lead.setReferredByEmployee(userRepository.findById(req.getReferredByEmployeeId())
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "User not found with id: " + req.getReferredByEmployeeId())));
        } else {
            lead.setReferredByEmployee(null);
        }

        lead.setReferrerName(req.getReferrerName());
        lead.setReferrerContact(req.getReferrerContact());
        lead.setReferralNotes(req.getReferralNotes());

        Lead saved = leadRepository.save(lead);
        logActivity(saved, "UPDATED", "Referral details updated.", user);
        return saved;
    }

    public List<LeadAssignment> getAssignments(Long leadId) {
        return leadAssignmentRepository.findByLeadIdOrderByAssignedDateDesc(leadId);
    }

    // =====================================================================
    // Follow-ups
    // =====================================================================

    public List<LeadFollowup> getFollowups(Long leadId) {
        return leadFollowupRepository.findByLeadIdOrderByFollowupDateDesc(leadId);
    }

    @Transactional
    public LeadFollowup addFollowup(Long leadId, LeadFollowup followup, User currentUser) {
        Lead lead = getLeadById(leadId);
        followup.setLead(lead);
        followup.setPerformedBy(currentUser);
        if (followup.getStatus() == null) followup.setStatus("Completed");
        LeadFollowup saved = leadFollowupRepository.save(followup);

        lead.setLastFollowUp(LocalDateTime.now());
        lead.setLastContactAt(LocalDateTime.now());
        lead.setNextFollowUpDate(followup.getNextFollowupDate());
        lead.setNextFollowUpTime(followup.getNextFollowupTime());
        lead.setFollowUpCount((lead.getFollowUpCount() == null ? 0 : lead.getFollowUpCount()) + 1);
        lead.setFollowUpOutcome(followup.getOutcome());
        leadRepository.save(lead);

        if (Boolean.TRUE.equals(followup.getReminderEnabled()) && followup.getNextFollowupDate() != null) {
            LeadReminder reminder = new LeadReminder();
            reminder.setLead(lead);
            reminder.setTitle("Follow-up: " + lead.getName());
            reminder.setTaskType("Call Customer");
            reminder.setPriority(followup.getPriority() != null ? followup.getPriority() : "Medium");
            reminder.setReminderTime(followup.getNextFollowupDate().atTime(
                    followup.getNextFollowupTime() != null ? followup.getNextFollowupTime()
                            : java.time.LocalTime.of(9, 0)));
            reminder.setDescription("Scheduled from follow-up log");
            reminder.setAssignedTo(currentUser != null ? currentUser : lead.getAssignedSalesExecutive());
            leadReminderRepository.save(reminder);
        }

        logActivity(lead, "FOLLOW_UP",
                "Follow-up added via " + followup.getMethod() + ". Outcome: " + followup.getOutcome(),
                currentUser);
        return saved;
    }

    // =====================================================================
    // Communications
    // =====================================================================

    public List<LeadCommunication> getCommunications(Long leadId) {
        return leadCommunicationRepository
                .findByLeadIdOrderByCommunicationDateDescCommunicationTimeDesc(leadId);
    }

    @Transactional
    public LeadCommunication addCommunication(Long leadId, LeadCommunication communication, User currentUser) {
        Lead lead = getLeadById(leadId);
        communication.setLead(lead);
        communication.setPerformedBy(currentUser);
        if (communication.getCommunicationDate() == null) {
            communication.setCommunicationDate(LocalDate.now());
        }
        LeadCommunication saved = leadCommunicationRepository.save(communication);

        lead.setLastContactAt(LocalDateTime.now());
        leadRepository.save(lead);

        logActivity(lead, "COMMUNICATION",
                communication.getCommunicationType() + " logged: "
                        + (communication.getSummary() != null ? communication.getSummary() : ""),
                currentUser);
        return saved;
    }

    // =====================================================================
    // Notes
    // =====================================================================

    public List<LeadNote> getNotes(Long leadId) {
        return leadNoteRepository.findByLeadIdOrderByCreatedAtDesc(leadId);
    }

    @Transactional
    public LeadNote addNote(Long leadId, String content, User currentUser) {
        Lead lead = getLeadById(leadId);
        LeadNote note = new LeadNote();
        note.setLead(lead);
        note.setContent(content);
        note.setAuthor(currentUser);
        LeadNote saved = leadNoteRepository.save(note);
        String text = content == null ? "" : content.trim();
        logActivity(lead, "NOTE_ADDED", text.isEmpty() ? "Note added."
                : "Note: " + (text.length() > 500 ? text.substring(0, 500) + "…" : text), currentUser);
        return saved;
    }

    @Transactional
    public void deleteNote(Long leadId, Long noteId, User currentUser) {
        LeadNote note = leadNoteRepository.findById(noteId)
                .orElseThrow(() -> new ResourceNotFoundException("Note not found with id: " + noteId));
        if (!note.getLead().getId().equals(leadId)) {
            throw new ResourceNotFoundException("Note does not belong to lead " + leadId);
        }
        leadNoteRepository.delete(note);
        logActivity(note.getLead(), "NOTE_DELETED", "Note removed.", currentUser);
    }

    // =====================================================================
    // Documents
    // =====================================================================

    public List<LeadDocument> getDocuments(Long leadId) {
        return leadDocumentRepository.findByLeadId(leadId);
    }

    @Transactional
    public LeadDocument addDocument(Long leadId, LeadDocument document, User currentUser) {
        Lead lead = getLeadById(leadId);
        document.setLead(lead);
        document.setUploadedBy(currentUser);
        LeadDocument saved = leadDocumentRepository.save(document);
        logActivity(lead, "DOCUMENT_ADDED",
                "Document uploaded: " + document.getFileName()
                        + (document.getCategory() != null ? " (" + document.getCategory() + ")" : ""),
                currentUser);
        // A document on the lead counts as requirement info captured ("Requirement Collected").
        publishRequirementCollected(lead.getId(), currentUser, "a document was added to the lead");
        return saved;
    }

    /** Rename / re-type / describe a lead document, or point it at an edited file ({fileUrl}). */
    @Transactional
    public LeadDocument updateDocument(Long leadId, Long documentId, Map<String, String> body, User currentUser) {
        LeadDocument document = leadDocumentRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document not found with id: " + documentId));
        if (!document.getLead().getId().equals(leadId)) {
            throw new ResourceNotFoundException("Document does not belong to lead " + leadId);
        }
        String fileName = body.get("fileName");
        if (fileName != null && !fileName.isBlank()) {
            document.setFileName(fileName.length() > 200 ? fileName.substring(0, 200) : fileName.trim());
        }
        String type = body.get("documentType");
        if (type != null && !type.isBlank()) document.setDocumentType(type.trim());
        String description = body.get("description");
        if (description != null) document.setDescription(description.isBlank() ? null : description.trim());
        String fileUrl = body.get("fileUrl");
        if (fileUrl != null && !fileUrl.isBlank()) document.setFileUrl(fileUrl);
        LeadDocument saved = leadDocumentRepository.save(document);
        logActivity(document.getLead(), "DOCUMENT_UPDATED", "Document updated: " + saved.getFileName(), currentUser);
        return saved;
    }

    @Transactional
    public void deleteDocument(Long leadId, Long documentId, User currentUser) {
        LeadDocument document = leadDocumentRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("Document not found with id: " + documentId));
        if (!document.getLead().getId().equals(leadId)) {
            throw new ResourceNotFoundException("Document does not belong to lead " + leadId);
        }
        leadDocumentRepository.delete(document);
        logActivity(document.getLead(), "DOCUMENT_DELETED",
                "Document removed: " + document.getFileName(), currentUser);
    }

    // =====================================================================
    // Tasks (LeadReminder-backed)
    // =====================================================================

    public List<LeadReminder> getTasks(Long leadId) {
        return leadReminderRepository.findByLeadIdOrderByReminderTimeAsc(leadId);
    }

    @Transactional
    public LeadReminder addTask(Long leadId, LeadReminder task, User currentUser) {
        Lead lead = getLeadById(leadId);
        task.setLead(lead);
        if (task.getStatus() == null) task.setStatus("Pending");
        if (task.getAssignedTo() == null) {
            task.setAssignedTo(lead.getAssignedSalesExecutive() != null
                    ? lead.getAssignedSalesExecutive() : currentUser);
        }
        LeadReminder saved = leadReminderRepository.save(task);
        logActivity(lead, "TASK_CREATED",
                "Task created: " + (task.getTitle() != null ? task.getTitle() : task.getTaskType()),
                currentUser);
        if (saved.getAssignedTo() != null
                && (currentUser == null || !saved.getAssignedTo().getId().equals(currentUser.getId()))) {
            notificationService.dispatch("Lead task assigned",
                    "Task \"" + saved.getTitle() + "\" on " + lead.getLeadNumber() + " assigned to you.",
                    "LEAD", saved.getAssignedTo().getId(), "/leads/" + lead.getId());
        }
        return saved;
    }

    @Transactional
    public LeadReminder updateTaskStatus(Long leadId, Long taskId, String status, User currentUser) {
        LeadReminder task = leadReminderRepository.findById(taskId)
                .orElseThrow(() -> new ResourceNotFoundException("Task not found with id: " + taskId));
        if (!task.getLead().getId().equals(leadId)) {
            throw new ResourceNotFoundException("Task does not belong to lead " + leadId);
        }
        task.setStatus(status);
        if ("Completed".equalsIgnoreCase(status)) {
            task.setIsCompleted(true);
            task.setCompletedAt(LocalDateTime.now());
        } else {
            task.setIsCompleted(false);
            task.setCompletedAt(null);
        }
        LeadReminder saved = leadReminderRepository.save(task);
        logActivity(task.getLead(), "TASK_UPDATED",
                "Task \"" + (task.getTitle() != null ? task.getTitle() : task.getTaskType())
                        + "\" marked " + status, currentUser);
        return saved;
    }

    /** Full edit of a lead task — title, type, priority, schedule, assignee, status, description.
     *  Only non-null fields are applied (description is always applied so it can be cleared). */
    @Transactional
    public LeadReminder updateTask(Long leadId, Long taskId, LeadReminder patch, User currentUser) {
        LeadReminder task = leadReminderRepository.findById(taskId)
                .orElseThrow(() -> new ResourceNotFoundException("Task not found with id: " + taskId));
        if (!task.getLead().getId().equals(leadId)) {
            throw new ResourceNotFoundException("Task does not belong to lead " + leadId);
        }
        if (patch.getTitle() != null) task.setTitle(patch.getTitle());
        if (patch.getTaskType() != null) task.setTaskType(patch.getTaskType());
        if (patch.getPriority() != null) task.setPriority(patch.getPriority());
        if (patch.getReminderTime() != null) task.setReminderTime(patch.getReminderTime());
        if (patch.getDescription() != null) task.setDescription(patch.getDescription());
        if (patch.getStatus() != null) {
            task.setStatus(patch.getStatus());
            boolean done = "Completed".equalsIgnoreCase(patch.getStatus());
            task.setIsCompleted(done);
            task.setCompletedAt(done ? LocalDateTime.now() : null);
        }
        User priorAssignee = task.getAssignedTo();
        if (patch.getAssignedTo() != null && patch.getAssignedTo().getId() != null) {
            task.setAssignedTo(patch.getAssignedTo());
        }
        LeadReminder saved = leadReminderRepository.save(task);
        logActivity(task.getLead(), "TASK_UPDATED",
                "Task \"" + (task.getTitle() != null ? task.getTitle() : task.getTaskType()) + "\" updated",
                currentUser);
        // Notify a newly-assigned owner (unless they reassigned it to themselves).
        User newAssignee = saved.getAssignedTo();
        boolean reassigned = newAssignee != null
                && (priorAssignee == null || !newAssignee.getId().equals(priorAssignee.getId()));
        if (reassigned && (currentUser == null || !newAssignee.getId().equals(currentUser.getId()))) {
            notificationService.dispatch("Lead task assigned",
                    "Task \"" + saved.getTitle() + "\" on " + task.getLead().getLeadNumber() + " assigned to you.",
                    "LEAD", newAssignee.getId(), "/leads/" + task.getLead().getId());
        }
        return saved;
    }

    @Transactional
    public void deleteTask(Long leadId, Long taskId, User currentUser) {
        LeadReminder task = leadReminderRepository.findById(taskId)
                .orElseThrow(() -> new ResourceNotFoundException("Task not found with id: " + taskId));
        if (!task.getLead().getId().equals(leadId)) {
            throw new ResourceNotFoundException("Task does not belong to lead " + leadId);
        }
        Lead lead = task.getLead();
        String label = task.getTitle() != null ? task.getTitle() : task.getTaskType();
        leadReminderRepository.delete(task);
        logActivity(lead, "TASK_DELETED", "Task \"" + label + "\" deleted", currentUser);
    }

    // =====================================================================
    // Linked modules: site visits, measurements, quotations
    // =====================================================================

    public List<SiteVisit> getSiteVisits(Long leadId) {
        return siteVisitRepository.findByLeadIdAndIsDeletedFalseOrderByScheduledDateDesc(leadId);
    }

    @Transactional
    public SiteVisit scheduleSiteVisit(Long leadId, SiteVisit visit, User currentUser) {
        Lead lead = getLeadById(leadId);
        visit.setLead(lead);
        if (lead.getConvertedToCustomer() != null) visit.setCustomer(lead.getConvertedToCustomer());
        if (visit.getLocationAddress() == null) visit.setLocationAddress(lead.getSiteAddress());
        SiteVisit saved = siteVisitService.createSiteVisit(visit, currentUser);

        if (!LeadWorkflow.CLOSED_STATUSES.contains(lead.getStatus())
                && !Boolean.TRUE.equals(lead.getIsConverted())) {
            updateLeadStatus(leadId, "Site Visit Scheduled",
                    "Site visit " + saved.getVisitNumber() + " scheduled", currentUser);
        }
        lead.setSiteVisitRequired(true);
        lead.setSiteVisitDate(visit.getScheduledDate());
        leadRepository.save(lead);

        logActivity(lead, "SITE_VISIT_SCHEDULED",
                "Site visit " + saved.getVisitNumber() + " scheduled for " + visit.getScheduledDate(),
                currentUser);
        if (lead.getAssignedEngineer() != null) {
            notificationService.dispatch("Site visit scheduled",
                    "Site visit for " + lead.getLeadNumber() + " on " + visit.getScheduledDate() + ".",
                    "LEAD", lead.getAssignedEngineer().getId(), "/leads/" + lead.getId());
        }
        return saved;
    }

    public List<Measurement> getMeasurements(Long leadId) {
        return measurementRepository.findByLeadId(leadId);
    }

    public List<Quotation> getQuotations(Long leadId) {
        return quotationRepository.findByLeadIdOrderByCreatedAtDesc(leadId);
    }

    public List<Boq> getBoqs(Long leadId) {
        return boqRepository.findByLeadIdAndIsDeletedFalseOrderByIdDesc(leadId);
    }

    public List<Project> getProjects(Long leadId) {
        return projectRepository.findByLeadIdOrderByIdDesc(leadId);
    }

    // =====================================================================
    // Activity / history
    // =====================================================================

    public List<LeadActivity> getActivities(Long leadId) {
        return leadActivityRepository.findByLeadIdOrderByCreatedAtDesc(leadId);
    }

    public List<LeadStatusHistory> getStatusHistory(Long leadId) {
        return leadStatusHistoryRepository.findByLeadIdOrderByChangedAtDesc(leadId);
    }

    // =====================================================================
    // Lost / delete
    // =====================================================================

    @Transactional
    public Lead markAsLost(Long leadId, String reason, String competitor, String feedback, User currentUser) {
        return markAsLost(leadId, reason, competitor, feedback, null, null, currentUser);
    }

    /** Marks the lead lost; an optional win-back date plans a "try again" reminder for that day. */
    @Transactional
    public Lead markAsLost(Long leadId, String reason, String competitor, String feedback,
                           LocalDate winBackDate, String winBackNote, User currentUser) {
        Lead lead = getLeadById(leadId);
        lead.setLostReason(reason);
        lead.setCompetitor(competitor);
        lead.setCustomerFeedback(feedback);
        lead.setLeadTemperature("Cold");
        leadRepository.save(lead);
        Lead lost = updateLeadStatus(leadId, "Lost", reason, currentUser);
        if (winBackDate != null) scheduleWinBack(leadId, winBackDate, winBackNote, currentUser);
        return lost;
    }

    private static final String WIN_BACK_TASK = "Win-back";

    /**
     * Plans when to try a lost lead again: stores the date on the lead and replaces any pending win-back
     * reminder with one due that morning, assigned to the sales executive (else whoever planned it); the
     * daily lead reminder job notifies them. A null date cancels the plan.
     */
    @Transactional
    public Lead scheduleWinBack(Long leadId, LocalDate date, String note, User currentUser) {
        Lead lead = getLeadById(leadId);
        if (!"Lost".equals(lead.getStatus())) {
            throw new IllegalStateException("Win-back can only be planned for a lost lead.");
        }
        if (date != null && date.isBefore(LocalDate.now())) {
            throw new IllegalArgumentException("Win-back date can't be in the past.");
        }
        cancelPendingWinBack(lead);
        lead.setWinBackDate(date);
        lead.setWinBackNote(date == null || note == null || note.isBlank() ? null : note.trim());
        Lead saved = leadRepository.save(lead);

        if (date != null) {
            LeadReminder reminder = new LeadReminder();
            reminder.setLead(saved);
            reminder.setTitle("Win-back: try " + saved.getName() + " again");
            reminder.setTaskType(WIN_BACK_TASK);
            reminder.setPriority("Medium");
            reminder.setReminderTime(date.atTime(10, 0));
            String why = saved.getWinBackNote() != null ? saved.getWinBackNote()
                    : "Lost: " + (saved.getLostReason() != null ? saved.getLostReason() : "no reason given");
            reminder.setDescription(why.length() > 200 ? why.substring(0, 200) : why);
            reminder.setAssignedTo(saved.getAssignedSalesExecutive() != null ? saved.getAssignedSalesExecutive() : currentUser);
            leadReminderRepository.save(reminder);
            logActivity(saved, "WIN_BACK_PLANNED", "Win-back planned for " + date
                    + (saved.getWinBackNote() != null ? ": " + saved.getWinBackNote() : ""), currentUser);
        } else {
            logActivity(saved, "WIN_BACK_CANCELLED", "Win-back plan cleared", currentUser);
        }
        return saved;
    }

    private void cancelPendingWinBack(Lead lead) {
        for (LeadReminder r : leadReminderRepository.findByLeadIdOrderByReminderTimeAsc(lead.getId())) {
            if (WIN_BACK_TASK.equals(r.getTaskType()) && !Boolean.TRUE.equals(r.getIsCompleted())) {
                r.setStatus("Cancelled");
                r.setIsCompleted(true);
                r.setCompletedAt(LocalDateTime.now());
                leadReminderRepository.save(r);
            }
        }
    }

    /**
     * Brings a lost lead back into the pipeline: restores the status it had before it was lost (or the
     * one chosen), warms it up, optionally reassigns the sales executive and plans the next follow-up
     * (with a reminder), and closes any pending win-back reminder. The lost reason stays in the status
     * history and activity log. Lost never touched the lead's workflow tasks, so the journey resumes
     * where it stopped.
     */
    @Transactional
    public Lead reopenLead(Long leadId, String status, String remarks, Long assigneeId,
                           LocalDate followUpDate, User currentUser) {
        Lead lead = getLeadById(leadId);
        if (!"Lost".equals(lead.getStatus())) {
            throw new IllegalStateException("Only a lost lead can be reopened. Current status: " + lead.getStatus());
        }
        if (Boolean.FALSE.equals(lead.getCanReopen())) {
            throw new IllegalStateException("This lead is marked as not reopenable.");
        }
        if (remarks == null || remarks.isBlank()) {
            throw new IllegalArgumentException("Say why the lead is being reopened.");
        }
        String target = status != null && !status.isBlank() ? status : statusBeforeLost(leadId);
        if (LeadWorkflow.CLOSED_STATUSES.contains(target)) {
            throw new IllegalArgumentException("Reopen to an open status, not " + target + ".");
        }

        String wasLostFor = lead.getLostReason();
        cancelPendingWinBack(lead);
        lead.setWinBackDate(null);
        lead.setWinBackNote(null);
        lead.setLostReason(null);
        lead.setLeadTemperature("Warm");
        leadRepository.save(lead);
        if (assigneeId != null) applyAssignment(lead, assigneeId, "Sales Executive", currentUser);

        Lead reopened = updateLeadStatus(leadId, target, "Reopened: " + remarks.trim(), currentUser);
        logActivity(reopened, "REOPENED", "Lead reopened from Lost"
                + (wasLostFor != null ? " (was lost: " + wasLostFor + ")" : "") + ". " + remarks.trim(), currentUser);

        if (followUpDate != null) {
            reopened.setNextFollowUpDate(followUpDate);
            reopened.setNextFollowUpTime(null);
            leadRepository.save(reopened);
            LeadReminder reminder = new LeadReminder();
            reminder.setLead(reopened);
            reminder.setTitle("Follow-up: " + reopened.getName() + " (reopened)");
            reminder.setTaskType("Call Customer");
            reminder.setPriority("High");
            reminder.setReminderTime(followUpDate.atTime(9, 0));
            String why = remarks.trim();
            reminder.setDescription(why.length() > 200 ? why.substring(0, 200) : why);
            reminder.setAssignedTo(reopened.getAssignedSalesExecutive() != null
                    ? reopened.getAssignedSalesExecutive() : currentUser);
            leadReminderRepository.save(reminder);
        }
        return reopened;
    }

    /**
     * Undo a conversion: the project(s) made from this lead are deleted (blocked while they hold payments or
     * live invoices), converted quotations go back to Approved, and the lead returns to the status it had
     * before it became a project.
     */
    @Transactional
    public Lead undoConversion(Long leadId, String remarks, User user) {
        Lead lead = getLeadById(leadId);
        if (!Boolean.TRUE.equals(lead.getIsConverted())) throw new IllegalStateException("This lead has not been converted.");
        if (remarks == null || remarks.isBlank()) throw new IllegalArgumentException("Please give a remark for undoing the conversion.");
        String note = remarks.trim();
        for (Project p : projectRepository.findByLeadIdOrderByIdDesc(leadId)) {
            projectService.deleteProject(p.getId(), "Conversion undone: " + note, user);
        }
        for (Quotation q : quotationRepository.findByLeadIdOrderByCreatedAtDesc(leadId)) {
            if ("CONVERTED".equals(q.getStatus())) { q.setStatus("APPROVED"); quotationRepository.save(q); }
        }
        String target = "Quotation Approved";
        for (LeadStatusHistory h : leadStatusHistoryRepository.findByLeadIdOrderByChangedAtDesc(leadId)) {
            if (List.of("Project Confirmed", "Project Started", "Completed").contains(h.getNewStatus())) {
                String before = h.getOldStatus();
                if (before != null && !List.of("Project Confirmed", "Project Started", "Completed", "Lost", "Cancelled").contains(before)) target = before;
                break;
            }
        }
        lead.setIsConverted(false);
        lead.setConvertedToProject(null);
        lead.setConvertedBy(null);
        lead.setConvertedDate(null);
        leadRepository.save(lead);
        Lead moved = updateLeadStatus(leadId, target, "Conversion undone: " + note, user);
        logActivity(moved, "CONVERSION_UNDONE", "Conversion undone, moved back to " + target + ". Remark: " + note, user);
        return moved;
    }

    /** The status a lead had just before it was last marked Lost ("Contacted" when unknown). */
    public String statusBeforeLost(Long leadId) {
        for (LeadStatusHistory h : leadStatusHistoryRepository.findByLeadIdOrderByChangedAtDesc(leadId)) {
            if ("Lost".equals(h.getNewStatus())) {
                String before = h.getOldStatus();
                return before != null && !LeadWorkflow.CLOSED_STATUSES.contains(before) ? before : "Contacted";
            }
        }
        return "Contacted";
    }

    /** Soft delete: the lead and its full history remain in the database. */
    @Transactional
    public void deleteLead(Long id, String reason, User currentUser) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Please give a remark for deleting this lead.");
        Lead lead = getLeadById(id);
        lead.setDeleteReason(reason.trim());
        lead.setIsDeleted(true);
        lead.setDeletedAt(LocalDateTime.now());
        lead.setDeletedBy(currentUser != null ? currentUser.getEmail() : "system");
        leadRepository.save(lead);
        logActivity(lead, "DELETED", "Lead deleted. Remark: " + reason.trim(), currentUser);
    }

    // =====================================================================
    // Conversion
    // =====================================================================

    /** Legacy conversion endpoint behaviour: customer only. */
    @Transactional
    public Customer convertLeadToCustomer(Long leadId, User user) {
        LeadConversionResultDTO result = convertLead(leadId, new LeadConversionRequest(), user);
        return customerRepository.findById(result.getCustomerId()).orElseThrow();
    }

    /**
     * Conversion: creates the customer and re-links every quotation, site visit and measurement of
     * the lead so no history is lost. A Project is never created here — it's only ever created once
     * a Quotation for this lead is approved and converted (see QuotationService.convertToProject),
     * which is also what marks this lead as having a converted project.
     */
    @Transactional
    public LeadConversionResultDTO convertLead(Long leadId, LeadConversionRequest request, User user) {
        Lead lead = getLeadById(leadId);
        if (Boolean.TRUE.equals(lead.getIsConverted())) {
            throw new IllegalStateException("Lead is already converted.");
        }

        // 1. Customer — reuse an existing record matched by email (then phone) rather than always
        //    creating a duplicate. This is what connects a website-registered client (who already
        //    has a Customer + portal login) to the project born from this lead: the project lands on
        //    THEIR customer id, so it shows up in their portal automatically.
        Customer customer = findExistingCustomerForLead(lead);
        boolean isNewCustomer = (customer == null);
        if (isNewCustomer) customer = new Customer();
        fillCustomerFromLead(customer, lead, isNewCustomer);
        Customer savedCustomer = customerRepository.save(customer);

        // 2. Re-link history so nothing is orphaned
        List<Quotation> quotations = quotationRepository.findByLeadIdOrderByCreatedAtDesc(leadId);
        List<SiteVisit> visits = siteVisitRepository.findByLeadIdAndIsDeletedFalseOrderByScheduledDateDesc(leadId);
        for (SiteVisit visit : visits) {
            if (visit.getCustomer() == null) visit.setCustomer(savedCustomer);
            siteVisitRepository.save(visit);
        }
        List<Measurement> measurements = measurementRepository.findByLeadId(leadId);
        for (Measurement measurement : measurements) {
            if (measurement.getCustomer() == null) measurement.setCustomer(savedCustomer);
            measurementRepository.save(measurement);
        }
        List<Boq> boqs = boqRepository.findByLeadIdAndIsDeletedFalseOrderByIdDesc(leadId);
        for (Boq boq : boqs) {
            if (boq.getCustomer() == null) boq.setCustomer(savedCustomer);
            boqRepository.save(boq);
        }
        for (Quotation quotation : quotations) {
            if (quotation.getCustomer() == null) quotation.setCustomer(savedCustomer);
            quotationRepository.save(quotation);
        }
        List<Project> projects = projectRepository.findByLeadIdOrderByIdDesc(leadId);
        for (Project project : projects) {
            if (project.getCustomer() == null) project.setCustomer(savedCustomer);
            projectRepository.save(project);
        }

        // 3. Close out the lead (history stays linked via lead_id everywhere)
        lead.setIsConverted(true);
        lead.setConvertedToCustomer(savedCustomer);
        lead.setConvertedBy(user);
        lead.setConvertedDate(LocalDateTime.now());
        if (request != null) lead.setConversionNotes(request.getNotes());
        leadRepository.save(lead);

        updateLeadStatus(leadId, "Project Confirmed", "Converted to customer", user);
        logActivity(lead, "CONVERTED", "Lead converted. Customer #" + savedCustomer.getId(), user);
        notifyLeadTeam(lead, user, "Lead converted",
                lead.getLeadNumber() + " (" + lead.getName() + ") was converted to a customer.");

        LeadConversionResultDTO result = new LeadConversionResultDTO();
        result.setLeadId(lead.getId());
        result.setCustomerId(savedCustomer.getId());
        result.setCustomerName(savedCustomer.getName());
        result.setLinkedQuotations(quotations.size());
        result.setLinkedSiteVisits(visits.size());
        result.setLinkedMeasurements(measurements.size());
        return result;
    }

    /** Match an existing customer for this lead by email, then phone (so we reuse, not duplicate). */
    private Customer findExistingCustomerForLead(Lead lead) {
        String email = lead.getEmail();
        if (email != null && !email.isBlank()) {
            Customer c = customerRepository
                    .findFirstByEmailIgnoreCaseAndIsDeletedFalseOrderByIdAsc(email.trim()).orElse(null);
            if (c != null) return c;
        }
        String phone = lead.getMobileNumber();
        if (phone != null && !phone.isBlank()) {
            return customerRepository.findFirstByPhoneAndIsDeletedFalseOrderByIdAsc(phone.trim()).orElse(null);
        }
        return null;
    }

    /**
     * Copies lead details onto the customer. For a NEW customer everything is set; for an EXISTING
     * matched customer we only fill blanks, so we never clobber data the client (or staff) already
     * curated — e.g. a portal-registered customer's name/address stay intact.
     */
    private void fillCustomerFromLead(Customer customer, Lead lead, boolean isNew) {
        String preferredName = lead.getCompanyName() != null && !lead.getCompanyName().isEmpty()
                ? lead.getCompanyName() : lead.getName();
        if (isNew || isBlank(customer.getName())) customer.setName(preferredName);
        setIfBlank(isNew, customer.getEmail(), lead.getEmail(), customer::setEmail);
        setIfBlank(isNew, customer.getPhone(), lead.getMobileNumber(), customer::setPhone);
        setIfBlank(isNew, customer.getAlternatePhone(), lead.getAlternateMobile(), customer::setAlternatePhone);
        setIfBlank(isNew, customer.getWhatsappNumber(), lead.getWhatsappNumber(), customer::setWhatsappNumber);
        setIfBlank(isNew, customer.getCity(), lead.getCity(), customer::setCity);
        setIfBlank(isNew, customer.getDistrict(), lead.getDistrict(), customer::setDistrict);
        setIfBlank(isNew, customer.getState(), lead.getState(), customer::setState);
        setIfBlank(isNew, customer.getPincode(), lead.getPincode(), customer::setPincode);
        setIfBlank(isNew, customer.getBillingAddress(), lead.getAddress(), customer::setBillingAddress);
        setIfBlank(isNew, customer.getSiteAddress(), lead.getSiteAddress(), customer::setSiteAddress);
        setIfBlank(isNew, customer.getGoogleMapLocation(), lead.getGoogleMapLocation(), customer::setGoogleMapLocation);
        setIfBlank(isNew, customer.getGstNumber(), lead.getGstNumber(), customer::setGstNumber);
        setIfBlank(isNew, customer.getContactPersonName(), lead.getContactPerson(), customer::setContactPersonName);
        setIfBlank(isNew, customer.getCompanyName(), lead.getCompanyName(), customer::setCompanyName);
        if (isNew) {
            customer.setCustomerSince(LocalDate.now());
            customer.setAssignedEmployee(lead.getAssignedSalesExecutive());
        }
    }

    /** Set the value only when creating, or when the current value is blank (fill-blanks). */
    private void setIfBlank(boolean isNew, String current, String value,
                            java.util.function.Consumer<String> setter) {
        if (value == null || value.isBlank()) return;
        if (isNew || isBlank(current)) setter.accept(value);
    }

    private boolean isBlank(String s) { return s == null || s.isBlank(); }

    // =====================================================================
    // Reports
    // =====================================================================

    public LeadReportsDTO getReports() {
        LeadReportsDTO reports = new LeadReportsDTO();

        List<LeadReportsDTO.SourceAnalysis> sources = new ArrayList<>();
        for (Object[] row : leadRepository.aggregateBySource()) {
            long total = ((Number) row[1]).longValue();
            long converted = ((Number) row[2]).longValue();
            sources.add(new LeadReportsDTO.SourceAnalysis((String) row[0], total, converted,
                    ((Number) row[3]).longValue(), toBigDecimal(row[4]),
                    total == 0 ? 0 : Math.round(converted * 1000.0 / total) / 10.0));
        }
        reports.setSourceAnalysis(sources);

        List<LeadReportsDTO.EmployeePerformance> performance = new ArrayList<>();
        for (Object[] row : leadRepository.aggregateByExecutive()) {
            long total = ((Number) row[2]).longValue();
            long converted = ((Number) row[3]).longValue();
            performance.add(new LeadReportsDTO.EmployeePerformance((Long) row[0], (String) row[1],
                    total, converted, ((Number) row[4]).longValue(), toBigDecimal(row[5]),
                    total == 0 ? 0 : Math.round(converted * 1000.0 / total) / 10.0));
        }
        reports.setEmployeePerformance(performance);

        List<LeadReportsDTO.MonthlyLeads> monthly = new ArrayList<>();
        for (Object[] row : leadRepository.aggregateMonthly(LocalDateTime.now().minusMonths(12))) {
            monthly.add(new LeadReportsDTO.MonthlyLeads((String) row[0],
                    ((Number) row[1]).longValue(), ((Number) row[2]).longValue()));
        }
        reports.setMonthlyLeads(monthly);

        List<LeadReportsDTO.LostReason> lostReasons = new ArrayList<>();
        for (Object[] row : leadRepository.aggregateLostReasons()) {
            lostReasons.add(new LeadReportsDTO.LostReason((String) row[0], ((Number) row[1]).longValue()));
        }
        reports.setLostReasons(lostReasons);

        List<LeadReportsDTO.ForecastRow> forecast = new ArrayList<>();
        BigDecimal pipelineTotal = BigDecimal.ZERO;
        for (Object[] row : leadRepository.aggregateOpenPipeline(LeadWorkflow.CLOSED_STATUSES)) {
            String status = (String) row[0];
            BigDecimal expected = toBigDecimal(row[2]);
            double weight = FORECAST_WEIGHTS.getOrDefault(status, 0.2);
            BigDecimal weighted = expected.multiply(BigDecimal.valueOf(weight))
                    .setScale(2, RoundingMode.HALF_UP);
            forecast.add(new LeadReportsDTO.ForecastRow(status, ((Number) row[1]).longValue(),
                    expected, weighted));
            pipelineTotal = pipelineTotal.add(expected);
        }
        reports.setRevenueForecast(forecast);
        reports.setTotalPipelineValue(pipelineTotal);

        reports.setAverageSalesCycleDays(leadRepository.averageSalesCycleDays());
        long total = leadRepository.countByIsDeletedFalse();
        long converted = leadRepository.countByIsDeletedFalseAndIsConvertedTrue();
        reports.setConversionRate(total == 0 ? 0 : Math.round(converted * 1000.0 / total) / 10.0);
        return reports;
    }

    private BigDecimal toBigDecimal(Object value) {
        if (value == null) return BigDecimal.ZERO;
        if (value instanceof BigDecimal bd) return bd;
        return new BigDecimal(value.toString());
    }

    // =====================================================================
    // Meta
    // =====================================================================

    public List<UserSummaryDTO> getAssignableUsers() {
        return userRepository.findAll().stream()
                .filter(u -> !Boolean.TRUE.equals(u.getIsDeleted()))
                .map(UserSummaryDTO::from)
                .toList();
    }

    public Map<String, Object> getMeta() {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("sources", LeadWorkflow.SOURCES);
        meta.put("types", LeadWorkflow.TYPES);
        meta.put("statuses", LeadWorkflow.STATUSES);
        meta.put("stages", LeadWorkflow.STAGES);
        meta.put("temperatures", LeadWorkflow.TEMPERATURES);
        meta.put("taskTypes", LeadWorkflow.TASK_TYPES);
        meta.put("documentCategories", LeadWorkflow.DOCUMENT_CATEGORIES);
        meta.put("communicationTypes", LeadWorkflow.COMMUNICATION_TYPES);
        return meta;
    }

    // =====================================================================
    // Helpers
    // =====================================================================

    /**
     * Who created this lead, resolved for display. The owner is a {@link User}; the human-friendly
     * employee code / designation live on the {@link Employee} master, bridged by shared email
     * (the same bridge the employee portal uses). Returns nulls gracefully for admin-created leads.
     */
    public Map<String, Object> getLeadCreator(Long leadId) {
        Lead lead = getLeadById(leadId);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("source", lead.getLeadSource());
        User owner = lead.getLeadOwner();
        out.put("userId", owner != null ? owner.getId() : null);
        out.put("name", owner != null ? owner.getName() : lead.getCreatedBy());
        out.put("email", owner != null ? owner.getEmail() : null);
        out.put("employeeCode", null);
        out.put("designation", null);
        if (owner != null && owner.getEmail() != null) {
            employeeRepository.findByUserIdAndIsDeletedFalse(owner.getId()).ifPresent(emp -> {
                out.put("employeeCode", emp.getEmployeeCode());
                out.put("designation", emp.getDesignation());
                out.put("name", (emp.getFirstName() != null || emp.getLastName() != null)
                        ? (java.util.stream.Stream.of(emp.getFirstName(), emp.getLastName())
                            .filter(java.util.Objects::nonNull).reduce((a, b) -> a + " " + b).orElse(owner.getName()))
                        : owner.getName());
                out.put("employeeId", emp.getId());
            });
        }
        // True when the lead came in through the field/employee portal (owner set + Employee source).
        out.put("fromEmployeePortal", owner != null && "Employee".equalsIgnoreCase(String.valueOf(lead.getLeadSource())));
        return out;
    }

    /** Adds (or, with add=false, removes) one lead manager; logged on the timeline. */
    @Transactional
    public Lead assignLeadManager(Long leadId, Long userId, boolean add, User by) {
        Lead lead = getLeadById(leadId);
        User mgr = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));
        if (add) {
            if (!lead.getLeadManagers().add(mgr)) return lead;
        } else if (!lead.getLeadManagers().removeIf(m -> m.getId().equals(userId))) {
            return lead;
        }
        leadRepository.save(lead);
        logActivity(lead, "LEAD_MANAGER", (add ? "Lead manager added: " : "Lead manager removed: ") + mgr.getName(), by);
        if (add && by != null && !mgr.getId().equals(by.getId())) {
            notificationService.dispatch("You manage a lead", "You are now a lead manager for " + lead.getName()
                    + ". You can edit its quote and create its project directly.", "LEAD", mgr.getId(), "/employee/tasks");
        }
        return lead;
    }

    public Map<String, Object> getLeadManagerInfo(Long leadId) {
        Lead lead = getLeadById(leadId);
        List<Map<String, Object>> managers = new ArrayList<>();
        for (User m : lead.getLeadManagers()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("userId", m.getId());
            e.put("name", m.getName());
            managers.add(e);
        }
        return Map.of("managers", managers);
    }

    /** Re-credits the lead to another employee (admin correction of "Lead by"); logged on the timeline. */
    @Transactional
    public Lead changeLeadCreator(Long leadId, Long userId, User changedBy) {
        Lead lead = getLeadById(leadId);
        User newOwner = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));
        User oldOwner = lead.getLeadOwner();
        if (oldOwner != null && oldOwner.getId().equals(newOwner.getId())) return lead;
        String before = oldOwner != null ? oldOwner.getName() : (lead.getCreatedBy() != null ? lead.getCreatedBy() : "—");
        lead.setLeadOwner(newOwner);
        leadRepository.save(lead);
        logActivity(lead, "CREATOR_CHANGED", "Lead by changed from " + before + " to " + newOwner.getName(), changedBy);
        return lead;
    }

    public void logActivity(Lead lead, String action, String description, User performedBy) {
        LeadActivity activity = new LeadActivity();
        activity.setLead(lead);
        activity.setAction(action);
        activity.setDescription(description);
        activity.setPerformedBy(performedBy);
        leadActivityRepository.save(activity);
    }

    /** Notify the lead's sales executive (and owner) unless they performed the action themselves. */
    private void notifyLeadTeam(Lead lead, User actor, String title, String message) {
        Set<Long> recipients = new LinkedHashSet<>();
        if (lead.getAssignedSalesExecutive() != null) recipients.add(lead.getAssignedSalesExecutive().getId());
        if (lead.getLeadOwner() != null) recipients.add(lead.getLeadOwner().getId());
        if (actor != null) recipients.remove(actor.getId());
        for (Long recipientId : recipients) {
            notificationService.dispatch(title, message, "LEAD", recipientId, "/leads/" + lead.getId());
        }
    }
}
