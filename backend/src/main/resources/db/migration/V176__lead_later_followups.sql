-- "Later Follow-ups": a lead someone parked by hand to come back to. NULL = not parked.
-- The follow-up date itself stays in leads.next_follow_up_date, so the existing reminders keep working.
ALTER TABLE leads
    ADD COLUMN later_since  DATETIME NULL,
    ADD COLUMN later_reason VARCHAR(255) NULL;
