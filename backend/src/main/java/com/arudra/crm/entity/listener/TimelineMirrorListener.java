package com.arudra.crm.entity.listener;

import com.arudra.crm.entity.BaseEntity;
import com.arudra.crm.entity.LeadActivity;
import com.arudra.crm.entity.LeadDocument;
import com.arudra.crm.entity.MeasurementActivityLog;
import com.arudra.crm.entity.ProjectActivityLog;
import com.arudra.crm.entity.QuotationActivity;
import com.arudra.crm.service.TimelineService;
import jakarta.persistence.PostPersist;

import java.time.LocalDateTime;

/**
 * Copies each new row of the older per-module logs into the unified lead → project timeline, so every
 * existing {@code logActivity(...)} / {@code new ProjectActivityLog()} call shows there without being
 * touched. Only ids are read from associations (no lazy loading inside the persist callback).
 */
public class TimelineMirrorListener {

    @PostPersist
    public void afterInsert(Object entity) {
        TimelineService t = TimelineService.get();
        if (t == null) return;
        if (entity instanceof LeadActivity a) {
            t.mirrorLeadActivity(a.getId(), id(a.getLead()), a.getAction(), a.getDescription(),
                    id(a.getPerformedBy()), at(a));
        } else if (entity instanceof LeadDocument d) {
            t.mirrorLeadDocument(d.getId(), id(d.getLead()), d.getFileName(), d.getCategory(), d.getDescription(),
                    id(d.getUploadedBy()), at(d));
        } else if (entity instanceof QuotationActivity a) {
            t.mirrorQuotationActivity(a.getId(), id(a.getQuotation()), a.getAction(), a.getDescription(),
                    id(a.getPerformedBy()), at(a));
        } else if (entity instanceof MeasurementActivityLog m) {
            t.mirrorMeasurementActivity(m.getId(), id(m.getMeasurement()), m.getActionType(), m.getDescription(),
                    m.getPerformedBy(), m.getActionTime() != null ? m.getActionTime() : at(m));
        } else if (entity instanceof ProjectActivityLog l) {
            t.mirrorProjectActivity(l.getId(), id(l.getProject()), l.getDescription(), id(l.getUser()), l.getRole(),
                    l.getTime() != null ? l.getTime() : at(l));
        }
    }

    private static Long id(BaseEntity e) { return e == null ? null : e.getId(); }

    private static LocalDateTime at(BaseEntity e) { return e.getCreatedAt() != null ? e.getCreatedAt() : LocalDateTime.now(); }
}
