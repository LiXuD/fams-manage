CREATE TABLE fams_initial_import_issue (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    batch_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    sheet_row INT NOT NULL,
    first_seen_at DATETIME(3) NOT NULL,
    calendar_snapshot_json JSON NOT NULL,
    due_at DATETIME(3) NULL,
    resolved_at DATETIME(3) NULL,
    active_guard TINYINT GENERATED ALWAYS AS (IF(resolved_at IS NULL, 1, NULL)) STORED,
    UNIQUE KEY uk_initial_import_issue_active (batch_id, sheet_row, active_guard),
    KEY idx_initial_import_issue_due (active_guard, due_at, id),
    CONSTRAINT fk_initial_import_issue_batch FOREIGN KEY (batch_id) REFERENCES fams_asset_import_batch(id),
    CONSTRAINT ck_initial_import_issue_sheet_row CHECK (sheet_row BETWEEN 2 AND 20001),
    CONSTRAINT ck_initial_import_issue_dates CHECK (
        (due_at IS NULL OR due_at >= first_seen_at) AND
        (resolved_at IS NULL OR resolved_at >= first_seen_at))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- The surviving preview has no per-row event time. Use its preview event, or the batch's
-- last update when older data lacks that event. Do not invent prior error episodes.
INSERT INTO fams_initial_import_issue (batch_id, sheet_row, first_seen_at, calendar_snapshot_json)
SELECT current_error.batch_id, current_error.sheet_row, current_error.observed_at,
       COALESCE((SELECT parameter.snapshot_json FROM fams_business_parameter_version parameter
                 WHERE parameter.effective_at <= current_error.observed_at
                 ORDER BY parameter.effective_at DESC, parameter.version DESC LIMIT 1), JSON_OBJECT())
FROM (
    SELECT row_result.batch_id, row_result.sheet_row,
           COALESCE((SELECT event.occurred_at FROM fams_asset_import_event event
                     WHERE event.batch_id=b.id AND event.action='ASSET_IMPORT_PREVIEWED'
                     ORDER BY event.id DESC LIMIT 1),
                    b.updated_at) AS observed_at
    FROM fams_asset_import_row row_result
    JOIN fams_asset_import_batch b ON b.id=row_result.batch_id
    WHERE row_result.row_status='ERROR'
) current_error;
