-- Admin-granted, per-employee permission to edit any lead from the employee portal.
ALTER TABLE employees ADD COLUMN can_edit_all_leads BOOLEAN NOT NULL DEFAULT FALSE;
