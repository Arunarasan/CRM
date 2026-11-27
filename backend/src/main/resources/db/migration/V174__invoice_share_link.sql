-- Customer invoice link (/invoice/{token}): no-login, read-only view of one invoice.
-- The token is made on first share and reused; share_enabled = false turns the link off.
ALTER TABLE invoices
    ADD COLUMN share_token VARCHAR(64) NULL,
    ADD COLUMN share_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN shared_at DATETIME NULL;

CREATE UNIQUE INDEX uk_invoices_share_token ON invoices (share_token);
