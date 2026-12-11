CREATE TABLE fams_initial_import_issue_evidence (
    id BIGINT NOT NULL AUTO_INCREMENT,
    issue_id BIGINT NOT NULL,
    recorded_by BIGINT NOT NULL,
    request_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    field_name VARCHAR(512) NOT NULL,
    detail VARCHAR(2000) NOT NULL,
    recorded_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_initial_issue_evidence_request (issue_id, recorded_by, request_key),
    KEY idx_initial_issue_evidence_history (issue_id, id),
    CONSTRAINT fk_initial_issue_evidence_issue FOREIGN KEY (issue_id) REFERENCES fams_initial_import_issue(id),
    CONSTRAINT fk_initial_issue_evidence_account FOREIGN KEY (recorded_by) REFERENCES fams_system_account(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
