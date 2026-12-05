-- Per-project incentive: the admin can set this project's total and fix individual people's amounts.
-- No rows = the Pay rules amount split evenly, as before.
CREATE TABLE project_incentive_pools (
    project_id BIGINT PRIMARY KEY,
    amount     DECIMAL(12,2) NOT NULL,
    updated_by BIGINT,
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE project_incentive_shares (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    user_id    BIGINT NOT NULL,
    amount     DECIMAL(12,2) NOT NULL,
    updated_by BIGINT,
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uq_pis_project_user (project_id, user_id)
);

-- Team chat @mentions (comma-separated user ids).
ALTER TABLE task_comments ADD COLUMN mentioned_user_ids VARCHAR(500) NULL;
