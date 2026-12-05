package com.fams.asset;

import java.util.List;
import java.util.Objects;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("fams-product")
class AssetLossRepository {
    private static final String ASSET_COLUMNS = """
            a.id,a.asset_code,a.name,a.version,a.lifecycle_status,a.custody_type,a.using_organization_id,
            a.responsible_employee_id,a.department_responsible_employee_id,a.storage_warehouse_id,
            a.current_location_id,a.card_stage,a.exception_status,a.serial_number,a.source_text
            """;
    private static final String ELIGIBLE = """
            FROM fams_asset a WHERE a.card_stage='ACTIVE' AND a.exception_status='NORMAL'
              AND a.lifecycle_status IN ('IN_STOCK','IN_USE','BORROWED')
              AND (? OR a.responsible_employee_id=? OR a.department_responsible_employee_id=?
                OR (? AND a.using_organization_id=?))
              AND NOT EXISTS (SELECT 1 FROM fams_asset_business_lock b
                WHERE b.asset_id=a.id AND b.released_at IS NULL)
            """;
    private static final DataClassRowMapper<AssetState> ASSET = new DataClassRowMapper<>(AssetState.class);
    private static final DataClassRowMapper<RecoveryDetails> DETAILS = new DataClassRowMapper<>(RecoveryDetails.class);
    private static final DataClassRowMapper<LocationState> LOCATION = new DataClassRowMapper<>(LocationState.class);

    private final JdbcTemplate db;

    AssetLossRepository(JdbcTemplate db) {
        this.db = db;
    }

    List<AssetState> eligible(boolean global, long employee, boolean manager, long organization, int limit, long offset) {
        return db.query("SELECT " + ASSET_COLUMNS + ELIGIBLE + "ORDER BY a.id DESC LIMIT ? OFFSET ?", ASSET,
                global, employee, employee, manager, organization, limit, offset);
    }

    long countEligible(boolean global, long employee, boolean manager, long organization) {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*) " + ELIGIBLE,
                Long.class, global, employee, employee, manager, organization));
    }

    AssetState eligibleAsset(long id, boolean global, long employee, boolean manager, long organization) {
        return db.query("SELECT " + ASSET_COLUMNS + ELIGIBLE + "AND a.id=?", ASSET,
                global, employee, employee, manager, organization, id).stream().findFirst().orElse(null);
    }

    AssetState findLocked(long id) {
        return db.query("SELECT " + ASSET_COLUMNS + " FROM fams_asset a WHERE a.id=? FOR UPDATE", ASSET, id)
                .stream().findFirst().orElse(null);
    }

    RecoveryDetails recoveryDetails(long id) {
        return db.queryForObject("""
                SELECT a.asset_code,a.serial_number,a.version,a.lifecycle_status,a.exception_status,
                       a.card_stage,a.current_location_id,l.name AS location_name,l.version AS location_version
                FROM fams_asset a LEFT JOIN fams_location l ON l.id=a.current_location_id WHERE a.id=?
                """, DETAILS, id);
    }

    boolean hasActiveLock(long id, boolean lock) {
        return !db.queryForList("SELECT id FROM fams_asset_business_lock WHERE asset_id=? AND released_at IS NULL"
                + (lock ? " FOR UPDATE" : ""), Long.class, id).isEmpty();
    }

    boolean lockActiveCustodian(long employee, Long organization) {
        return db.queryForList("""
                SELECT e.id FROM fams_employee e JOIN fams_organization o ON o.id=e.organization_id
                WHERE e.id=? AND e.status='ACTIVE' AND o.status='ACTIVE' AND e.organization_id=? FOR SHARE
                """, Long.class, employee, organization).size() == 1;
    }

    boolean lockActiveWarehouse(Long warehouse) {
        return db.queryForList("SELECT id FROM fams_warehouse WHERE id=? AND status='ACTIVE' FOR SHARE",
                Long.class, warehouse).size() == 1;
    }

    LocationState lockLocation(long location) {
        return db.query("SELECT status,version,warehouse_id FROM fams_location WHERE id=? FOR SHARE",
                LOCATION, location).stream().findFirst().orElse(null);
    }

    boolean lockActiveLocation(long location, long version) {
        return db.queryForList("SELECT id FROM fams_location WHERE id=? AND version=? AND status='ACTIVE' FOR SHARE",
                Long.class, location, version).size() == 1;
    }

    List<AssetLossPort.RecoveryLocation> recoveryLocations(int limit, long offset) {
        return db.query("SELECT id,name,version FROM fams_location WHERE status='ACTIVE' ORDER BY id LIMIT ? OFFSET ?",
                (row, index) -> new AssetLossPort.RecoveryLocation(row.getString("id"), row.getString("name"),
                        row.getLong("version")), limit, offset);
    }

    long countRecoveryLocations() {
        return Objects.requireNonNull(
                db.queryForObject("SELECT COUNT(*) FROM fams_location WHERE status='ACTIVE'", Long.class));
    }

    record AssetState(long id, String assetCode, String name, long version, String lifecycleStatus, String custodyType,
            Long usingOrganizationId, Long responsibleEmployeeId, Long departmentResponsibleEmployeeId,
            Long storageWarehouseId, Long currentLocationId, String cardStage, String exceptionStatus,
            String serialNumber, String sourceText) {}

    record RecoveryDetails(String assetCode, String serialNumber, long version, String lifecycleStatus,
            String exceptionStatus, String cardStage, Long currentLocationId, String locationName, Long locationVersion) {}

    record LocationState(String status, long version, Long warehouseId) {}
}
