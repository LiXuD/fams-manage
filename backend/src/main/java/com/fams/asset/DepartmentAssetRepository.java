package com.fams.asset;

import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("fams-product")
class DepartmentAssetRepository {
    private final JdbcTemplate db;

    DepartmentAssetRepository(JdbcTemplate db) {
        this.db = db;
    }

    List<Row> list(long organizationId, String custodyType, int limit, int offset) {
        return db.query("""
                SELECT a.id, a.asset_code, a.name, a.model, a.custody_type,
                       a.lifecycle_status, a.exception_status, l.name AS location_name,
                       e.name AS responsible_name
                FROM fams_asset a
                LEFT JOIN fams_location l ON l.id = a.current_location_id
                LEFT JOIN fams_employee e ON e.id = CASE a.custody_type
                    WHEN 'SHARED' THEN a.department_responsible_employee_id
                    ELSE a.responsible_employee_id END
                WHERE a.using_organization_id = ?
                  AND a.card_stage = 'ACTIVE'
                  AND a.lifecycle_status NOT IN ('WAITING_INBOUND', 'SCRAPPED')
                  AND a.custody_type IN ('SHARED', 'PERSONAL')
                  AND (? IS NULL OR a.custody_type = ?)
                ORDER BY a.id DESC
                LIMIT ? OFFSET ?
                """, (row, index) -> new Row(row.getString("id"), row.getString("asset_code"),
                row.getString("name"), row.getString("model"), row.getString("custody_type"),
                row.getString("lifecycle_status"), row.getString("exception_status"),
                row.getString("location_name"), row.getString("responsible_name")),
                organizationId, custodyType, custodyType, limit, offset);
    }

    record Row(String id, String assetCode, String name, String model, String custodyType,
               String lifecycle, String exception, String locationName, String responsibleName) {}
}
