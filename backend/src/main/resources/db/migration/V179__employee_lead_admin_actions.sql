-- Per-employee permissions for the lead actions that are otherwise admin-only.
ALTER TABLE employees
    ADD COLUMN can_delete_leads BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN can_convert_leads BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN can_assign_lead_team BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN can_close_leads BOOLEAN NOT NULL DEFAULT FALSE;
