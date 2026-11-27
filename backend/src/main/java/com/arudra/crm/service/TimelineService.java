package com.arudra.crm.service;

import com.arudra.crm.entity.CustomerPayment;
import com.arudra.crm.entity.User;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One continuous timeline per lead → project (table {@code timeline_events}, V172).
 *
 * <p>Events arrive two ways: the older per-module logs (lead / quotation / measurement / project activity,
 * lead documents) are mirrored in by {@link com.arudra.crm.entity.listener.TimelineMirrorListener} the moment
 * they're saved, and events those logs never had (payments, project-request approval, project document
 * uploads) are recorded here directly.
 *
 * <p>Everything is plain JDBC on the caller's connection, so it joins the caller's transaction and is safe
 * to call from a JPA entity callback. A failure is logged and swallowed: the timeline must never break the
 * business action it describes.
 */
@Service
public class TimelineService {

    private static final Logger LOG = LoggerFactory.getLogger(TimelineService.class);

    /** For the JPA entity listener, which Hibernate may create outside Spring. */
    private static volatile TimelineService instance;

    private final JdbcTemplate jdbc;

    public TimelineService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    void register() { instance = this; }

    public static TimelineService get() { return instance; }

    // =================================================================================================
    // Writing
    // =================================================================================================

    /** One event. Set leadId and/or projectId; the lead is filled in from the project when missing. */
    public static final class Entry {
        Long leadId, projectId, actorId, sourceId;
        String category, action, title, detail, refLabel, actorName, sourceType;
        BigDecimal amount;
        LocalDateTime occurredAt;

        public static Entry of(String category, String action, String title) {
            Entry e = new Entry();
            e.category = category; e.action = action; e.title = title;
            return e;
        }
        public Entry lead(Long id) { this.leadId = id; return this; }
        public Entry project(Long id) { this.projectId = id; return this; }
        public Entry detail(String d) { this.detail = d; return this; }
        public Entry ref(String r) { this.refLabel = r; return this; }
        public Entry amount(BigDecimal a) { this.amount = a; return this; }
        public Entry actor(Long id, String name) { this.actorId = id; this.actorName = name; return this; }
        public Entry actor(User u) { return u == null ? this : actor(u.getId(), null); }
        public Entry at(LocalDateTime t) { this.occurredAt = t; return this; }
        public Entry source(String type, Long id) { this.sourceType = type; this.sourceId = id; return this; }
    }

    public void record(Entry e) {
        try {
            if (e.leadId == null && e.projectId != null) e.leadId = leadOfProject(e.projectId);
            if (e.leadId == null && e.projectId == null) return;          // nothing to hang it on
            if (e.actorId == null && blank(e.actorName)) fillCurrentActor(e);
            else if (e.actorId != null && blank(e.actorName)) e.actorName = userName(e.actorId);
            jdbc.update("INSERT INTO timeline_events (lead_id, project_id, category, action, title, detail, ref_label, "
                            + "amount, actor_id, actor_name, occurred_at, source_type, source_id) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    e.leadId, e.projectId, cut(e.category, 30), cut(blankTo(e.action, "EVENT"), 100),
                    cut(blankTo(e.title, humanize(e.action)), 500), blank(e.detail) ? null : e.detail,
                    cut(e.refLabel, 100), e.amount, e.actorId, cut(e.actorName, 150),
                    Timestamp.valueOf(e.occurredAt != null ? e.occurredAt : LocalDateTime.now()),
                    cut(e.sourceType, 40), e.sourceId);
        } catch (Exception ex) {
            LOG.warn("Timeline event not recorded ({} {}): {}", e.category, e.action, ex.getMessage());
        }
    }

    // ---- mirrors of the older per-module logs (called from the entity listener; ids only) ------------

    public void mirrorLeadActivity(Long id, Long leadId, String action, String description, Long actorId, LocalDateTime at) {
        if (leadId == null || "DOCUMENT_ADDED".equals(action)) return;   // documents come from lead_documents
        record(Entry.of(leadActivityCategory(action, description), action, description)
                .lead(leadId).actor(actorId, null).at(at).source("LEAD_ACTIVITY", id));
    }

    public void mirrorLeadDocument(Long id, Long leadId, String fileName, String category, String description,
                                   Long actorId, LocalDateTime at) {
        if (leadId == null) return;
        record(Entry.of("DOCUMENT", "DOCUMENT_ADDED", "Document added: " + blankTo(fileName, "file"))
                .lead(leadId).detail(joinDot(category, description)).actor(actorId, null).at(at)
                .source("LEAD_DOCUMENT", id));
    }

    public void mirrorQuotationActivity(Long id, Long quotationId, String action, String description,
                                        Long actorId, LocalDateTime at) {
        if (quotationId == null) return;
        Map<String, Object> q = row("SELECT q.quotation_number, q.project_id, COALESCE(q.lead_id, p.lead_id) AS lead_id "
                + "FROM quotations q LEFT JOIN projects p ON p.id = q.project_id WHERE q.id = ?", quotationId);
        if (q == null) return;
        String title = !blank(description) ? description : "Quotation " + humanize(action).toLowerCase();
        record(Entry.of(quotationCategory(action), action, title)
                .lead(asLong(q.get("lead_id"))).project(asLong(q.get("project_id")))
                .ref((String) q.get("quotation_number")).actor(actorId, null).at(at)
                .source("QUOTATION_ACTIVITY", id));
    }

    public void mirrorMeasurementActivity(Long id, Long measurementId, String actionType, String description,
                                          String actorName, LocalDateTime at) {
        if (measurementId == null) return;
        Map<String, Object> m = row("SELECT m.measurement_number, m.project_id, COALESCE(m.lead_id, p.lead_id) AS lead_id "
                + "FROM measurements m LEFT JOIN projects p ON p.id = m.project_id WHERE m.id = ?", measurementId);
        if (m == null) return;
        String action = blankTo(actionType, "Updated").trim().toUpperCase().replace(' ', '_');
        String title = !blank(description) ? description : "Measurement " + blankTo(actionType, "updated").toLowerCase();
        record(Entry.of("MEASUREMENT", action, title)
                .lead(asLong(m.get("lead_id"))).project(asLong(m.get("project_id")))
                .ref((String) m.get("measurement_number")).actor(null, blankTo(actorName, "System")).at(at)
                .source("MEASUREMENT_ACTIVITY", id));
    }

    public void mirrorProjectActivity(Long id, Long projectId, String description, Long actorId, String role, LocalDateTime at) {
        if (projectId == null || blank(description)) return;
        Entry e = Entry.of(projectActivityCategory(description), "PROJECT_ACTIVITY", description)
                .project(projectId).at(at).source("PROJECT_ACTIVITY", id);
        if (actorId != null) e.actor(actorId, null); else e.actor(null, blankTo(role, "System"));
        record(e);
    }

    // ---- events the older logs never had -------------------------------------------------------------

    public void projectDocumentAdded(Long docId, Long projectId, String fileName, String documentType, String remarks, User by) {
        record(Entry.of("DOCUMENT", "DOCUMENT_ADDED", "Document added: " + blankTo(fileName, "file"))
                .project(projectId).detail(joinDot(documentType, remarks)).actor(by)
                .source("PROJECT_DOCUMENT", docId));
    }

    public void projectDocumentDeleted(Long docId, Long projectId, String fileName) {
        record(Entry.of("DOCUMENT", "DOCUMENT_DELETED", "Document removed: " + blankTo(fileName, "file"))
                .project(projectId).source("PROJECT_DOCUMENT", docId));
    }

    /** A payment was entered — confirmed straight away, or collected in the field and waiting for approval. */
    public void paymentRecorded(CustomerPayment p) {
        boolean pending = "PENDING_APPROVAL".equals(p.getStatus());
        payment(p, pending ? "PAYMENT_PENDING" : "PAYMENT_RECEIVED",
                "Payment " + inr(p.getAmount()) + (pending ? " collected — waiting for approval" : " received"), null);
    }

    public void paymentApproved(CustomerPayment p) {
        payment(p, "PAYMENT_APPROVED", "Payment " + inr(p.getAmount()) + " approved", null);
    }

    public void paymentRejected(CustomerPayment p, String reason) {
        payment(p, "PAYMENT_REJECTED", "Payment " + inr(p.getAmount()) + " rejected",
                blank(reason) ? null : "Reason: " + reason.trim());
    }

    public void paymentEdited(CustomerPayment p, BigDecimal oldAmount) {
        boolean changed = oldAmount != null && p.getAmount() != null && oldAmount.compareTo(p.getAmount()) != 0;
        payment(p, "PAYMENT_EDITED", changed
                ? "Payment changed " + inr(oldAmount) + " → " + inr(p.getAmount())
                : "Payment " + inr(p.getAmount()) + " details edited", null);
    }

    public void paymentDeleted(CustomerPayment p, String reason) {
        payment(p, "PAYMENT_DELETED", "Payment " + inr(p.getAmount()) + " deleted",
                blank(reason) ? null : "Reason: " + reason.trim());
    }

    private void payment(CustomerPayment p, String action, String title, String extra) {
        if (p == null || p.getProject() == null || p.getProject().getId() == null) return;
        String collector = p.getCollectedBy() != null && p.getCollectedBy().getId() != null
                ? userName(p.getCollectedBy().getId()) : null;
        String detail = joinDot(
                p.getPaymentMethod() == null ? null : p.getPaymentMethod().replace('_', ' '),
                collector == null ? null : "collected by " + collector,
                blank(p.getReferenceNumber()) ? null : "Ref " + p.getReferenceNumber(),
                extra);
        record(Entry.of("PAYMENT", action, title).project(p.getProject().getId())
                .detail(detail).ref(p.getPaymentNumber()).amount(p.getAmount())
                .source("CUSTOMER_PAYMENT", p.getId()));
    }

    // =================================================================================================
    // Reading
    // =================================================================================================

    /** The lead's whole story, including its project(s) once converted. Newest first. */
    public List<Map<String, Object>> forLead(Long leadId) {
        return query("WHERE t.lead_id = ?", leadId);
    }

    /** The project's story, starting with the lead it came from. Newest first. */
    public List<Map<String, Object>> forProject(Long projectId) {
        Long leadId = leadOfProject(projectId);
        if (leadId == null) return query("WHERE t.project_id = ?", projectId);
        return query("WHERE t.project_id = ? OR (t.lead_id = ? AND t.project_id IS NULL)", projectId, leadId);
    }

    /**
     * Each lead's newest timeline event, for the Leads list — one query for the whole page.
     * Returns leadId → {at, title, category, actorName}; leads with no events are absent.
     */
    public Map<Long, Map<String, Object>> latestForLeads(java.util.Collection<Long> leadIds) {
        Map<Long, Map<String, Object>> out = new java.util.HashMap<>();
        if (leadIds == null || leadIds.isEmpty()) return out;
        String in = String.join(",", java.util.Collections.nCopies(leadIds.size(), "?"));
        try {
            jdbc.query("SELECT lead_id, occurred_at, title, category, actor_name FROM ("
                    + " SELECT t.lead_id, t.occurred_at, t.title, t.category, t.actor_name,"
                    + " ROW_NUMBER() OVER (PARTITION BY t.lead_id ORDER BY t.occurred_at DESC, t.id DESC) AS rn"
                    + " FROM timeline_events t WHERE t.lead_id IN (" + in + ")) x WHERE x.rn = 1", rs -> {
                Map<String, Object> m = new LinkedHashMap<>();
                Timestamp at = rs.getTimestamp("occurred_at");
                m.put("at", at == null ? null : at.toLocalDateTime().toString());
                m.put("title", rs.getString("title"));
                m.put("category", rs.getString("category"));
                m.put("actorName", rs.getString("actor_name"));
                out.put(rs.getLong("lead_id"), m);
            }, leadIds.toArray());
        } catch (Exception ex) {
            LOG.warn("Latest lead activity not loaded: {}", ex.getMessage());   // the list still loads
        }
        return out;
    }

    private List<Map<String, Object>> query(String where, Object... args) {
        List<Map<String, Object>> out = new ArrayList<>();
        jdbc.query("SELECT t.id, t.lead_id, t.project_id, t.category, t.action, t.title, t.detail, t.ref_label, "
                + "t.amount, t.actor_name, t.occurred_at, t.source_type, t.source_id, pr.project_code "
                + "FROM timeline_events t LEFT JOIN projects pr ON pr.id = t.project_id "
                + where + " ORDER BY t.occurred_at DESC, t.id DESC LIMIT 2000", rs -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("leadId", (Long) rs.getObject("lead_id", Long.class));
            m.put("projectId", (Long) rs.getObject("project_id", Long.class));
            m.put("projectCode", rs.getString("project_code"));
            m.put("category", rs.getString("category"));
            m.put("action", rs.getString("action"));
            m.put("title", rs.getString("title"));
            m.put("detail", rs.getString("detail"));
            m.put("refLabel", rs.getString("ref_label"));
            m.put("amount", rs.getBigDecimal("amount"));
            m.put("actorName", rs.getString("actor_name"));
            Timestamp at = rs.getTimestamp("occurred_at");
            m.put("occurredAt", at == null ? null : at.toLocalDateTime().toString());
            m.put("sourceType", rs.getString("source_type"));
            m.put("sourceId", (Long) rs.getObject("source_id", Long.class));
            out.add(m);
        }, args);
        return out;
    }

    // =================================================================================================
    // Categories (kept in step with the V172 backfill)
    // =================================================================================================

    static String leadActivityCategory(String action, String description) {
        String a = action == null ? "" : action;
        if (a.startsWith("DOCUMENT")) return "DOCUMENT";
        if (a.equals("NOTE_ADDED") || a.equals("NOTE_DELETED")) {
            String d = description == null ? "" : description;
            // The project-request flow speaks through lead notes; show those as approvals.
            if (d.contains("Customer agreed to quote") || d.contains("Project request rejected")) return "APPROVAL";
            return "NOTE";
        }
        if (a.startsWith("TASK") || a.equals("DAILY_REPORT")) return "TASK";
        if (a.equals("FOLLOW_UP") || a.equals("COMMUNICATION")) return "COMMUNICATION";
        if (a.equals("STATUS_CHANGED") || a.equals("STAGE_CHANGED") || a.equals("CONVERTED")
                || a.equals("CONVERSION_UNDONE") || a.equals("REOPENED") || a.equals("DELETED")
                || a.equals("DUPLICATED") || a.startsWith("WIN_BACK")) return "STATUS";
        return "LEAD";
    }

    static String quotationCategory(String action) {
        return switch (action == null ? "" : action) {
            case "APPROVED", "CUSTOMER_APPROVED", "SIGNED", "ITEMS_APPROVED", "ITEMS_REJECTED",
                 "APPROVAL_STATUS", "REJECTED" -> "APPROVAL";
            default -> "QUOTATION";
        };
    }

    static String projectActivityCategory(String description) {
        String d = description == null ? "" : description.toLowerCase();
        if (d.contains("refund") || d.contains("payment") || d.contains("advance")) return "PAYMENT";
        if (d.contains("invoice")) return "BILLING";
        if (d.contains("document") || d.contains("photo")) return "DOCUMENT";
        if (d.contains("daily report") || d.contains("task")) return "TASK";
        if (d.contains("approv") || d.contains("reject")) return "APPROVAL";
        return "PROJECT";
    }

    // =================================================================================================
    // Helpers
    // =================================================================================================

    private Long leadOfProject(Long projectId) {
        Map<String, Object> r = row("SELECT lead_id FROM projects WHERE id = ?", projectId);
        return r == null ? null : asLong(r.get("lead_id"));
    }

    private String userName(Long userId) {
        Map<String, Object> r = row("SELECT name FROM users WHERE id = ?", userId);
        return r == null ? null : (String) r.get("name");
    }

    private void fillCurrentActor(Entry e) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth.getName() == null) return;
        Map<String, Object> r = row("SELECT id, name FROM users WHERE email = ?", auth.getName());
        if (r != null) { e.actorId = asLong(r.get("id")); e.actorName = (String) r.get("name"); }
    }

    private Map<String, Object> row(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static Long asLong(Object o) { return o == null ? null : ((Number) o).longValue(); }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    private static String blankTo(String s, String fallback) { return blank(s) ? fallback : s; }

    private static String cut(String s, int max) { return s == null ? null : s.length() > max ? s.substring(0, max) : s; }

    private static String humanize(String action) {
        if (blank(action)) return "Event";
        String s = action.replace('_', ' ').toLowerCase();
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String joinDot(String... parts) {
        StringBuilder b = new StringBuilder();
        for (String p : parts) {
            if (blank(p)) continue;
            if (b.length() > 0) b.append(" · ");
            b.append(p.trim());
        }
        return b.length() == 0 ? null : b.toString();
    }

    /** ₹ with Indian digit grouping (1,23,456), paise only when there are any. */
    static String inr(BigDecimal v) {
        if (v == null) return "₹0";
        BigDecimal a = v.abs().setScale(2, RoundingMode.HALF_UP);
        String whole = a.toBigInteger().toString();
        String paise = a.remainder(BigDecimal.ONE).signum() == 0 ? "" : a.toPlainString().substring(a.toPlainString().indexOf('.'));
        StringBuilder g = new StringBuilder();
        int n = whole.length();
        if (n <= 3) g.append(whole);
        else {
            String head = whole.substring(0, n - 3);
            for (int i = 0; i < head.length(); i++) {
                if (i > 0 && (head.length() - i) % 2 == 0) g.append(',');
                g.append(head.charAt(i));
            }
            g.append(',').append(whole.substring(n - 3));
        }
        return (v.signum() < 0 ? "-₹" : "₹") + g + paise;
    }
}
