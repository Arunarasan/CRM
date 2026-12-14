-- Who set a lead's map location, and when. Older pins keep NULL (unknown).
ALTER TABLE leads
    ADD COLUMN location_set_at DATETIME(6) NULL,
    ADD COLUMN location_set_by VARCHAR(255) NULL;
