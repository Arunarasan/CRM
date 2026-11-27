-- One continuous timeline per lead → project.
-- Every event (lead changes, notes, documents, measurements, quotations, customer approvals, payments,
-- project activity) lands here with its exact time and who did it. lead_id is stamped on project events
-- too (from projects.lead_id), so a lead's timeline continues into its project and the project's timeline
-- starts with the lead's history. Written by TimelineService; the older per-module logs stay as they are.

CREATE TABLE timeline_events (
    id           BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    lead_id      BIGINT        NULL,
    project_id   BIGINT        NULL,
    category     VARCHAR(30)   NOT NULL,   -- LEAD, STATUS, NOTE, TASK, COMMUNICATION, DOCUMENT, MEASUREMENT,
                                           -- QUOTATION, APPROVAL, PAYMENT, BILLING, PROJECT
    action       VARCHAR(100)  NOT NULL,
    title        VARCHAR(500)  NOT NULL,
    detail       TEXT          NULL,
    ref_label    VARCHAR(100)  NULL,       -- quote / payment number etc.
    amount       DECIMAL(15,2) NULL,
    actor_id     BIGINT        NULL,
    actor_name   VARCHAR(150)  NULL,
    occurred_at  DATETIME(6)   NOT NULL,
    source_type  VARCHAR(40)   NULL,       -- table the event came from, with source_id
    source_id    BIGINT        NULL,
    created_at   DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    KEY idx_te_lead (lead_id, occurred_at),
    KEY idx_te_project (project_id, occurred_at),
    KEY idx_te_source (source_type, source_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------------------------------
-- Backfill: copy past history in with its original times.
-- ---------------------------------------------------------------------------------------------------

-- Lead activity (DOCUMENT_ADDED comes from lead_documents below, so it isn't doubled).
INSERT INTO timeline_events (lead_id, project_id, category, action, title, actor_id, actor_name, occurred_at, source_type, source_id)
SELECT la.lead_id, NULL,
       CASE
         WHEN la.action LIKE 'DOCUMENT%' THEN 'DOCUMENT'
         WHEN la.action IN ('NOTE_ADDED', 'NOTE_DELETED') THEN 'NOTE'
         WHEN la.action LIKE 'TASK%' OR la.action = 'DAILY_REPORT' THEN 'TASK'
         WHEN la.action IN ('FOLLOW_UP', 'COMMUNICATION') THEN 'COMMUNICATION'
         WHEN la.action IN ('STATUS_CHANGED', 'STAGE_CHANGED', 'CONVERTED', 'CONVERSION_UNDONE', 'REOPENED',
                            'DELETED', 'DUPLICATED') OR la.action LIKE 'WIN_BACK%' THEN 'STATUS'
         ELSE 'LEAD'
       END,
       la.action,
       LEFT(COALESCE(NULLIF(TRIM(la.description), ''), REPLACE(la.action, '_', ' ')), 500),
       la.performed_by, u.name,
       COALESCE(la.created_at, NOW(6)), 'LEAD_ACTIVITY', la.id
FROM lead_activities la
LEFT JOIN users u ON u.id = la.performed_by
WHERE la.action <> 'DOCUMENT_ADDED';

-- Lead documents (lead page uploads, employee-app photos, call recordings).
INSERT INTO timeline_events (lead_id, project_id, category, action, title, detail, actor_id, actor_name, occurred_at, source_type, source_id)
SELECT d.lead_id, NULL, 'DOCUMENT', 'DOCUMENT_ADDED',
       LEFT(CONCAT('Document added: ', d.file_name), 500),
       NULLIF(CONCAT_WS(' · ', NULLIF(d.category, ''), NULLIF(d.description, '')), ''),
       d.uploaded_by, u.name,
       COALESCE(d.created_at, NOW(6)), 'LEAD_DOCUMENT', d.id
FROM lead_documents d
LEFT JOIN users u ON u.id = d.uploaded_by;

-- Quotation activity (created, sent, revised, customer approved, signed …).
INSERT INTO timeline_events (lead_id, project_id, category, action, title, ref_label, actor_id, actor_name, occurred_at, source_type, source_id)
SELECT COALESCE(q.lead_id, p.lead_id), q.project_id,
       CASE WHEN qa.action IN ('APPROVED', 'CUSTOMER_APPROVED', 'SIGNED', 'ITEMS_APPROVED', 'ITEMS_REJECTED',
                               'APPROVAL_STATUS', 'REJECTED') THEN 'APPROVAL' ELSE 'QUOTATION' END,
       qa.action,
       LEFT(COALESCE(NULLIF(TRIM(qa.description), ''), CONCAT('Quotation ', LOWER(REPLACE(qa.action, '_', ' ')))), 500),
       q.quotation_number,
       qa.performed_by, u.name,
       COALESCE(qa.created_at, NOW(6)), 'QUOTATION_ACTIVITY', qa.id
FROM quotation_activities qa
JOIN quotations q ON q.id = qa.quotation_id
LEFT JOIN projects p ON p.id = q.project_id
LEFT JOIN users u ON u.id = qa.performed_by
WHERE q.lead_id IS NOT NULL OR q.project_id IS NOT NULL;

-- Measurement activity.
INSERT INTO timeline_events (lead_id, project_id, category, action, title, ref_label, actor_name, occurred_at, source_type, source_id)
SELECT COALESCE(m.lead_id, p.lead_id), m.project_id, 'MEASUREMENT',
       LEFT(UPPER(REPLACE(COALESCE(NULLIF(ml.action_type, ''), 'UPDATED'), ' ', '_')), 100),
       LEFT(COALESCE(NULLIF(TRIM(ml.description), ''), CONCAT('Measurement ', LOWER(COALESCE(ml.action_type, 'updated')))), 500),
       m.measurement_number,
       LEFT(ml.performed_by, 150),
       COALESCE(ml.action_time, ml.created_at, NOW(6)), 'MEASUREMENT_ACTIVITY', ml.id
FROM measurement_activity_logs ml
JOIN measurements m ON m.id = ml.measurement_id
LEFT JOIN projects p ON p.id = m.project_id
WHERE m.lead_id IS NOT NULL OR m.project_id IS NOT NULL;

-- Project activity log.
INSERT INTO timeline_events (lead_id, project_id, category, action, title, actor_id, actor_name, occurred_at, source_type, source_id)
SELECT p.lead_id, pl.project_id,
       CASE
         WHEN LOWER(pl.description) LIKE '%refund%' OR LOWER(pl.description) LIKE '%payment%'
              OR LOWER(pl.description) LIKE '%advance%' THEN 'PAYMENT'
         WHEN LOWER(pl.description) LIKE '%invoice%' THEN 'BILLING'
         WHEN LOWER(pl.description) LIKE '%document%' OR LOWER(pl.description) LIKE '%photo%' THEN 'DOCUMENT'
         WHEN LOWER(pl.description) LIKE '%daily report%' OR LOWER(pl.description) LIKE '%task%' THEN 'TASK'
         WHEN LOWER(pl.description) LIKE '%approv%' OR LOWER(pl.description) LIKE '%reject%' THEN 'APPROVAL'
         ELSE 'PROJECT'
       END,
       'PROJECT_ACTIVITY',
       LEFT(pl.description, 500),
       pl.user_id, COALESCE(u.name, pl.role),
       COALESCE(pl.log_time, pl.created_at, NOW(6)), 'PROJECT_ACTIVITY', pl.id
FROM project_activity_logs pl
JOIN projects p ON p.id = pl.project_id
LEFT JOIN users u ON u.id = pl.user_id;

-- Project documents uploaded directly on the project (not the pre-sales copies made at conversion).
INSERT INTO timeline_events (lead_id, project_id, category, action, title, detail, actor_id, actor_name, occurred_at, source_type, source_id)
SELECT p.lead_id, d.project_id, 'DOCUMENT', 'DOCUMENT_ADDED',
       LEFT(CONCAT('Document added: ', d.file_name), 500),
       NULLIF(CONCAT_WS(' · ', NULLIF(d.document_type, ''), NULLIF(d.remarks, '')), ''),
       d.uploaded_by_id, u.name,
       COALESCE(d.upload_date, d.created_at, NOW(6)), 'PROJECT_DOCUMENT', d.id
FROM project_documents d
JOIN projects p ON p.id = d.project_id
LEFT JOIN users u ON u.id = d.uploaded_by_id
WHERE d.remarks IS NULL OR (d.remarks NOT LIKE '%Imported from lead%' AND d.remarks NOT LIKE '%Imported from measurement%'
                            AND d.remarks NOT LIKE 'Taken at handover%');

-- Customer payments on projects (one event per payment, in its current state).
INSERT INTO timeline_events (lead_id, project_id, category, action, title, detail, ref_label, amount, actor_id, actor_name, occurred_at, source_type, source_id)
SELECT p.lead_id, cp.project_id, 'PAYMENT',
       CASE cp.status WHEN 'PENDING_APPROVAL' THEN 'PAYMENT_PENDING' WHEN 'REJECTED' THEN 'PAYMENT_REJECTED'
                      ELSE 'PAYMENT_RECEIVED' END,
       CONCAT('Payment ₹',
              IF(cp.amount = FLOOR(cp.amount), FORMAT(cp.amount, 0, 'en_IN'), FORMAT(cp.amount, 2, 'en_IN')),
              CASE cp.status WHEN 'PENDING_APPROVAL' THEN ' collected — waiting for approval'
                             WHEN 'REJECTED' THEN ' rejected' ELSE ' received' END),
       NULLIF(CONCAT_WS(' · ', NULLIF(REPLACE(cp.payment_method, '_', ' '), ''),
                        CONCAT('collected by ', u.name), CONCAT('Ref ', NULLIF(cp.reference_number, ''))), ''),
       cp.payment_number, cp.amount,
       cp.collected_by_id, u.name,
       COALESCE(cp.created_at, TIMESTAMP(cp.payment_date), NOW(6)), 'CUSTOMER_PAYMENT', cp.id
FROM customer_payments cp
JOIN projects p ON p.id = cp.project_id
LEFT JOIN users u ON u.id = cp.collected_by_id
WHERE cp.is_deleted = 0;
