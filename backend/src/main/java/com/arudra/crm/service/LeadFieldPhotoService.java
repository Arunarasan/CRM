package com.arudra.crm.service;

import com.arudra.crm.entity.*;
import com.arudra.crm.repository.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Photos and videos the field team captured for a lead that are NOT lead documents: site-visit media,
 * requirement-form photos and task progress / note / attachment images. Shown read-only on the office's
 * lead page so nothing an employee uploads is out of sight.
 */
@Service
@RequiredArgsConstructor
public class LeadFieldPhotoService {

    private static final Set<String> MEDIA_EXT = Set.of(
            "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp", "mp4", "mov", "3gp");

    private final LeadDocumentRepository leadDocumentRepository;
    private final SiteVisitRepository siteVisitRepository;
    private final SiteVisitMediaRepository siteVisitMediaRepository;
    private final LeadTaskSubmissionRepository submissionRepository;
    private final TaskRepository taskRepository;
    private final TaskAttachmentRepository attachmentRepository;
    private final TaskProgressUpdateRepository progressUpdateRepository;
    private final TaskCommentRepository commentRepository;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(Long leadId) {
        Collector out = new Collector();
        // Already listed as lead documents — don't show the same file twice.
        leadDocumentRepository.findByLeadId(leadId).forEach(d -> out.seen.add(d.getFileUrl()));

        for (SiteVisit v : siteVisitRepository.findByLeadIdAndIsDeletedFalseOrderByScheduledDateDesc(leadId)) {
            for (SiteVisitMedia m : siteVisitMediaRepository.findBySiteVisitId(v.getId())) {
                if (Boolean.TRUE.equals(m.getIsDeleted())) continue;
                out.add("visit" + m.getId(), "Site visit", m.getFileUrl(), m.getDescription(), name(m.getUploadedBy()),
                        m.getUploadTime() != null ? m.getUploadTime() : m.getCreatedAt());
            }
        }

        for (LeadTaskSubmission s : submissionRepository.findByLeadIdOrderBySubmittedAtDesc(leadId)) {
            int i = 0;
            for (JsonNode n : readArray(s.getMediaJson())) {
                out.add("form" + s.getId() + "-" + i++, "Task form", n.path("url").asText(null),
                        n.path("caption").asText(null), s.getSubmittedByName(), s.getSubmittedAt());
            }
        }

        for (Task t : taskRepository.findByLeadId(leadId)) {
            if (Boolean.TRUE.equals(t.getIsDeleted())) continue;
            for (TaskAttachment a : attachmentRepository.findByTaskId(t.getId())) {
                out.add("att" + a.getId(), t.getTaskName(), a.getFileUrl(), a.getFileName(), null, a.getCreatedAt());
            }
            for (TaskProgressUpdate u : progressUpdateRepository.findByTaskIdOrderByCreatedAtDesc(t.getId())) {
                if (u.getMedia() == null) continue;
                for (TaskProgressMedia pm : u.getMedia()) {
                    out.add("prog" + pm.getId(), t.getTaskName(), pm.getFileUrl(), pm.getCaption(),
                            name(u.getEmployee()), u.getCreatedAt());
                }
            }
            for (TaskComment c : commentRepository.findByTaskIdOrderByCreatedAtDesc(t.getId())) {
                out.add("note" + c.getId(), t.getTaskName(), c.getImageUrl(), null, name(c.getAuthor()), c.getCreatedAt());
            }
        }

        out.rows.sort(Comparator.comparing((Map<String, Object> m) -> (LocalDateTime) m.get("createdAt"),
                Comparator.nullsLast(Comparator.reverseOrder())));
        return out.rows;
    }

    private static final class Collector {
        final Set<String> seen = new HashSet<>();
        final List<Map<String, Object>> rows = new ArrayList<>();

        void add(String key, String source, String url, String note, String addedBy, LocalDateTime at) {
            if (url == null || url.isBlank()) return;
            String path = url.split("\\?")[0];
            String ext = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            if (!MEDIA_EXT.contains(ext) || !seen.add(url)) return;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", key);
            m.put("source", source);
            m.put("fileUrl", url);
            m.put("note", note);
            m.put("addedBy", addedBy);
            m.put("createdAt", at);
            rows.add(m);
        }
    }

    private Iterable<JsonNode> readArray(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            JsonNode n = objectMapper.readTree(json);
            return n.isArray() ? n : List.of();
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String name(User u) {
        return u != null ? u.getName() : null;
    }
}
