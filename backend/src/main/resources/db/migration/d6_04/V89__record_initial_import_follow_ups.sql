CREATE TABLE fams_initial_import_follow_up (
    issue_id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    recorded_by BIGINT NOT NULL,
    reason VARCHAR(1000) NOT NULL,
    next_date DATE NOT NULL,
    next_due_at DATETIME(3) NOT NULL,
    recorded_at DATETIME(3) NOT NULL,
    PRIMARY KEY (issue_id, version),
    CONSTRAINT fk_initial_follow_up_issue FOREIGN KEY (issue_id) REFERENCES fams_initial_import_issue(id),
    CONSTRAINT fk_initial_follow_up_actor FOREIGN KEY (recorded_by) REFERENCES fams_system_account(id),
    CONSTRAINT ck_initial_follow_up_dates CHECK (next_due_at > recorded_at AND version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
