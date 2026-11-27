-- Older "Note added." lead activities carried no text. Give their timeline rows the note itself: the note
-- written on the same lead by the same person within a few seconds of the activity. The approval wording
-- the project-request flow writes as notes is categorised as an approval, as TimelineService does live.

UPDATE timeline_events t
JOIN lead_notes n
  ON n.lead_id = t.lead_id
 AND (n.author_id <=> t.actor_id)
 AND n.created_at BETWEEN t.occurred_at - INTERVAL 5 SECOND AND t.occurred_at + INTERVAL 5 SECOND
SET t.title = LEFT(CONCAT('Note: ', TRIM(n.content)), 500),
    t.category = IF(n.content LIKE '%Customer agreed to quote%' OR n.content LIKE '%Project request rejected%',
                    'APPROVAL', t.category)
WHERE t.source_type = 'LEAD_ACTIVITY'
  AND t.action = 'NOTE_ADDED'
  AND t.title = 'Note added.';
