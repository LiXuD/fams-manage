package com.fams.asset;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;

/** Formal custody belongs to the asset domain; approval and transfer locks belong to the caller. */
@Component
@Profile("fams-product")
@Transactional(propagation = Propagation.MANDATORY)
public class AssetTransferPort {
    /**
     * Requested transfer target accepted by the calling domain. The existing JSON form is also
     * read from stored transfer targets. {@code referenceVersions} pins the optimistic version the operator saw for each
     * referenced master-data row. A target without reference versions cannot be validated.
     *
     * @param owningOrganizationId optional new owning organization; null leaves ownership untouched
     * @param custodyType target custody, STORAGE when the source is in stock and PERSONAL or SHARED
     *     otherwise
     * @param usingOrganizationId using organization, required for PERSONAL and SHARED, forbidden for
     *     STORAGE
     * @param employeeId receiver employee, required for PERSONAL and SHARED, forbidden for STORAGE
     * @param warehouseId storage warehouse, required for STORAGE and forbidden otherwise
     * @param locationId target location; a BIN for storage custody, a non-BIN otherwise
     * @param referenceVersions pinned master-data versions
     */
    public record Target(
            Long owningOrganizationId,
            String custodyType,
            Long usingOrganizationId,
            Long employeeId,
            Long warehouseId,
            long locationId,
            ReferenceVersions referenceVersions) {}

    /**
     * Pins the reference rows that participate in asset locking. Jackson retains the original
     * version object, including extra entries, for historical snapshots and request fingerprints.
     */
    public static final class ReferenceVersions {
        @JsonValue
        private final Map<String, Long> wire;

        private final Long owningOrganization;
        private final Long location;
        private final Long warehouse;
        private final Long usingOrganization;
        private final Long employee;

        private ReferenceVersions(Map<String, Long> wire) {
            this.wire = Map.copyOf(wire);
            owningOrganization = this.wire.get("owningOrganization");
            location = this.wire.get("location");
            warehouse = this.wire.get("warehouse");
            usingOrganization = this.wire.get("usingOrganization");
            employee = this.wire.get("employee");
        }

        /** Converts the historical JSON object to immutable reference pins. */
        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static ReferenceVersions fromWire(Map<String, Long> wire) {
            return new ReferenceVersions(wire);
        }

        /** Checks all submitted versions, including entries preserved for wire compatibility. */
        public boolean containsNegativeVersion() {
            return wire.values().stream().anyMatch(version -> version < 0);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ReferenceVersions versions && wire.equals(versions.wire);
        }

        @Override
        public int hashCode() {
            return wire.hashCode();
        }
    }

    /**
     * Locked asset facts shared with callers. Snake_case JSON names are persisted verbatim
     * into transfer source snapshots and asset event details.
     */
    public record Snapshot(
            @JsonProperty("id") Long id,
            @JsonProperty("version") long version,
            @JsonProperty("asset_code") String assetCode,
            @JsonProperty("name") String name,
            @JsonProperty("owning_organization_id") Long owningOrganizationId,
            @JsonProperty("custody_type") String custodyType,
            @JsonProperty("using_organization_id") Long usingOrganizationId,
            @JsonProperty("responsible_employee_id") Long responsibleEmployeeId,
            @JsonProperty("department_responsible_employee_id") Long departmentResponsibleEmployeeId,
            @JsonProperty("storage_warehouse_id") Long storageWarehouseId,
            @JsonProperty("current_location_id") Long currentLocationId,
            @JsonProperty("lifecycle_status") String lifecycleStatus,
            @JsonProperty("exception_status") String exceptionStatus,
            @JsonProperty("card_stage") String cardStage,
            @JsonProperty("parameter_version_id") Long parameterVersionId) {
    }

    /** Validated custody change; snake_case names match the persisted after-snapshot shape. */
    public record Custody(
            @JsonProperty("owning_organization_id") Long owningOrganizationId,
            @JsonProperty("custody_type") String custodyType,
            @JsonProperty("using_organization_id") Long usingOrganizationId,
            @JsonProperty("responsible_employee_id") Long responsibleEmployeeId,
            @JsonProperty("department_responsible_employee_id") Long departmentResponsibleEmployeeId,
            @JsonProperty("storage_warehouse_id") Long storageWarehouseId,
            @JsonProperty("current_location_id") long currentLocationId) {
    }

    /** Custody plus the written asset version, as stored in transfer after-snapshots. */
    public record After(
            @JsonProperty("owning_organization_id") Long owningOrganizationId,
            @JsonProperty("custody_type") String custodyType,
            @JsonProperty("using_organization_id") Long usingOrganizationId,
            @JsonProperty("responsible_employee_id") Long responsibleEmployeeId,
            @JsonProperty("department_responsible_employee_id") Long departmentResponsibleEmployeeId,
            @JsonProperty("storage_warehouse_id") Long storageWarehouseId,
            @JsonProperty("current_location_id") long currentLocationId,
            @JsonProperty("version") long version) {
        /**
         * Widens a validated custody change into the stored after-snapshot by appending the asset
         * version the write produced. The seven custody components are copied in order and keep
         * their frozen snake_case JSON names, so the resulting record serializes into the transfer
         * after-snapshot exactly like a row read back from the database.
         *
         * @param custody validated custody change to widen
         * @param version asset version after the guarded update, conventionally the source version
         *     plus one
         * @return after-snapshot record carrying the seven custody keys plus {@code version}
         */
        public static After of(Custody custody, long version) {
            return new After(
                    custody.owningOrganizationId(),
                    custody.custodyType(),
                    custody.usingOrganizationId(),
                    custody.responsibleEmployeeId(),
                    custody.departmentResponsibleEmployeeId(),
                    custody.storageWarehouseId(),
                    custody.currentLocationId(),
                    version);
        }
    }

    private static final DataClassRowMapper<Snapshot> SNAPSHOT_ROW = new DataClassRowMapper<>(Snapshot.class);
    private static final DataClassRowMapper<ReferenceRow> REFERENCE_ROW = new DataClassRowMapper<>(ReferenceRow.class);
    private static final DataClassRowMapper<LocationRow> LOCATION_ROW = new DataClassRowMapper<>(LocationRow.class);
    private static final DataClassRowMapper<EmployeeRow> EMPLOYEE_ROW = new DataClassRowMapper<>(EmployeeRow.class);

    private interface VersionedReference {
        String status();

        long version();
    }

    private record ReferenceRow(String status, long version) implements VersionedReference {}

    private record LocationRow(String status, long version, String locationType, Long warehouseId)
            implements VersionedReference {}

    private record EmployeeRow(String status, long version, Long organizationId) implements VersionedReference {}

    private final JdbcTemplate db;
    private final AssetMapper mapper;
    private final ObjectMapper json;

    AssetTransferPort(JdbcTemplate db, AssetMapper mapper, ObjectMapper json) {
        this.db = db;
        this.mapper = mapper;
        this.json = json;
    }

    /**
     * Locks a transferable asset and projects the fifteen frozen snapshot columns. The
     * {@code FOR UPDATE} lock is held for the caller's whole transaction, so the before-snapshot
     * embedded in the transfer event cannot drift from the row that is finally written. Only an
     * ACTIVE, NORMAL card that is IN_STOCK or IN_USE may be transferred; a scrapped, borrowed,
     * under-repair or exceptional card is reported as a changed source.
     *
     * @param id fams_asset primary key to lock and project
     * @param version optimistic version the caller read when it built the transfer request
     * @return before-snapshot whose snake_case keys are persisted verbatim into transfer snapshots
     *     and event details
     * @throws AssetHandoverPort.Failure 404 with code ASSET_NOT_FOUND when no such asset exists, or
     *     409 with code TRANSFER_SOURCE_CHANGED when the version, card stage, exception status or
     *     lifecycle no longer allow a transfer
     */
    public Snapshot snapshot(long id, long version) {
        var rows = db.query("""
                SELECT id,version,asset_code,name,owning_organization_id,custody_type,
                       using_organization_id,responsible_employee_id,department_responsible_employee_id,
                       storage_warehouse_id,current_location_id,lifecycle_status,exception_status,card_stage,
                       parameter_version_id
                FROM fams_asset WHERE id=? FOR UPDATE
                """, SNAPSHOT_ROW, id);
        if (rows.isEmpty()) {
            throw new AssetHandoverPort.Failure("ASSET_NOT_FOUND", 404);
        }
        var row = rows.getFirst();
        if (row.version() != version
                || !"ACTIVE".equals(row.cardStage())
                || !"NORMAL".equals(row.exceptionStatus())
                || !("IN_STOCK".equals(row.lifecycleStatus()) || "IN_USE".equals(row.lifecycleStatus()))) {
            throw new AssetHandoverPort.Failure("TRANSFER_SOURCE_CHANGED", 409);
        }
        Objects.requireNonNull(row.currentLocationId());
        Objects.requireNonNull(row.parameterVersionId());
        return row;
    }

    /**
     * Validates a requested target against a locked source and returns the custody values to write.
     * Every referenced master-data row is locked {@code FOR UPDATE} and compared against the pinned
     * version, so an organization, warehouse, location or employee edited behind the operator's back
     * is refused rather than silently accepted. Storage custody demands a BIN location inside the
     * requested warehouse and forbids any using organization or employee; personal and shared custody
     * demand a non-BIN location, a using organization and an employee that belongs to it, and shared
     * custody additionally demands an enabled account holding the department asset manager role. The
     * receiver employee is routed to the personal or the shared responsibility column by custody.
     * Finally the target must actually differ from the source, because a no-op transfer would still
     * burn an asset version and emit a misleading event.
     *
     * @param source locked before-snapshot produced by {@link #snapshot(long, long)}
     * @param target requested target with pinned reference versions
     * @return validated custody change in the persisted after-snapshot shape
     * @throws AssetHandoverPort.Failure 400 with code TRANSFER_TARGET_INVALID when reference versions
     *     are missing, the custody type contradicts the source lifecycle, or the required and
     *     forbidden fields for that custody are wrong; 400 with code TRANSFER_NO_CHANGE when the
     *     target equals the source; 409 with code TRANSFER_REFERENCE_CHANGED when a referenced row
     *     is missing, inactive or no longer at its pinned version; 409 with code
     *     TRANSFER_TARGET_INVALID when the location type contradicts the custody or the employee
     *     belongs to another organization; and 409 with code TRANSFER_SHARED_RECEIVER_INVALID when a
     *     shared receiver has no enabled department asset manager account
     */
    public Custody validateTarget(Snapshot source, Target target) {
        boolean stock = "IN_STOCK".equals(source.lifecycleStatus());
        if (target.referenceVersions() == null
                || stock != "STORAGE".equals(target.custodyType())
                || !(stock
                        || "PERSONAL".equals(target.custodyType())
                        || "SHARED".equals(target.custodyType()))) {
            throw new AssetHandoverPort.Failure("TRANSFER_TARGET_INVALID", 400);
        }
        var versions = target.referenceVersions();
        if (target.owningOrganizationId() != null) {
            lockReference("SELECT status,version FROM fams_organization WHERE id=? FOR UPDATE",
                    REFERENCE_ROW, target.owningOrganizationId(), versions.owningOrganization);
        }
        var location = lockReference(
                "SELECT status,version,location_type,warehouse_id FROM fams_location WHERE id=? FOR UPDATE",
                LOCATION_ROW, target.locationId(), versions.location);
        if (stock) {
            validateStockDestination(target, versions, location);
        } else {
            validateUserDestination(location, target, versions);
        }
        var result = new Custody(
                target.owningOrganizationId(),
                target.custodyType(),
                target.usingOrganizationId(),
                "PERSONAL".equals(target.custodyType()) ? target.employeeId() : null,
                "SHARED".equals(target.custodyType()) ? target.employeeId() : null,
                target.warehouseId(),
                target.locationId());
        requireCustodyChange(source, result);
        return result;
    }

    private void validateStockDestination(Target target, ReferenceVersions versions, LocationRow location) {
        if (target.warehouseId() == null
                || target.usingOrganizationId() != null
                || target.employeeId() != null) {
            throw new AssetHandoverPort.Failure("TRANSFER_TARGET_INVALID", 400);
        }
        lockReference("SELECT status,version FROM fams_warehouse WHERE id=? FOR UPDATE",
                REFERENCE_ROW, target.warehouseId(), versions.warehouse);
        if (!"BIN".equals(location.locationType())
                || !Objects.equals(location.warehouseId(), target.warehouseId())) {
            throw new AssetHandoverPort.Failure("TRANSFER_TARGET_INVALID", 409);
        }
    }

    private void validateUserDestination(LocationRow location, Target target, ReferenceVersions versions) {
        if ("BIN".equals(location.locationType())) {
            throw new AssetHandoverPort.Failure("TRANSFER_TARGET_INVALID", 409);
        }
        if (target.usingOrganizationId() == null
                || target.employeeId() == null
                || target.warehouseId() != null) {
            throw new AssetHandoverPort.Failure("TRANSFER_TARGET_INVALID", 400);
        }
        lockReference("SELECT status,version FROM fams_organization WHERE id=? FOR UPDATE",
                REFERENCE_ROW, target.usingOrganizationId(), versions.usingOrganization);
        var employee = lockReference(
                "SELECT status,version,organization_id FROM fams_employee WHERE id=? FOR UPDATE",
                EMPLOYEE_ROW, target.employeeId(), versions.employee);
        if (!Objects.equals(employee.organizationId(), target.usingOrganizationId())) {
            throw new AssetHandoverPort.Failure("TRANSFER_TARGET_INVALID", 409);
        }
        if ("SHARED".equals(target.custodyType())
                && db.queryForList(
                                "SELECT a.id FROM fams_system_account a JOIN fams_account_role"
                                    + " r ON r.account_id=a.id WHERE a.employee_id=? AND"
                                    + " a.status='ENABLED' AND"
                                    + " r.role_code='DEPARTMENT_ASSET_MANAGER' FOR UPDATE",
                                Long.class, target.employeeId())
                        .isEmpty()) {
            throw new AssetHandoverPort.Failure("TRANSFER_SHARED_RECEIVER_INVALID", 409);
        }
    }

    private static void requireCustodyChange(Snapshot source, Custody result) {
        boolean changed =
                !Objects.equals(source.owningOrganizationId(), result.owningOrganizationId())
                        || !Objects.equals(source.custodyType(), result.custodyType())
                        || !Objects.equals(source.usingOrganizationId(), result.usingOrganizationId())
                        || !Objects.equals(source.responsibleEmployeeId(), result.responsibleEmployeeId())
                        || !Objects.equals(
                                source.departmentResponsibleEmployeeId(), result.departmentResponsibleEmployeeId())
                        || !Objects.equals(source.storageWarehouseId(), result.storageWarehouseId())
                        || !Objects.equals(source.currentLocationId(), result.currentLocationId());
        if (!changed) {
            throw new AssetHandoverPort.Failure("TRANSFER_NO_CHANGE", 400);
        }
    }

    private <T extends VersionedReference> T lockReference(
            String sql, RowMapper<T> mapper, long id, Long expectedVersion) {
        var rows = db.query(sql, mapper, id);
        if (rows.isEmpty()
                || !"ACTIVE".equals(rows.getFirst().status())
                || !Objects.equals(expectedVersion, rows.getFirst().version())) {
            throw new AssetHandoverPort.Failure("TRANSFER_REFERENCE_CHANGED", 409);
        }
        return rows.getFirst();
    }

    /**
     * Completes a transfer by locking the source, validating the target and writing formal custody
     * in one caller-owned transaction. The guarded update bumps the asset version and stamps the
     * actor and time, and a TRANSFER_COMPLETED event is written whose summary embeds both the
     * before-snapshot and the validated after-snapshot, so the movement history alone is enough to
     * reconstruct what changed. Approval and the transfer business lock remain the caller's
     * responsibility and are not re-checked here.
     *
     * @param id fams_asset primary key to transfer
     * @param version optimistic version the caller read when it built the transfer request
     * @param target requested target with pinned reference versions
     * @param actor account id recorded as updater and event actor
     * @param request transfer request id embedded in the event summary
     * @param time business timestamp written to the row and the event
     * @return after-snapshot carrying the seven custody keys plus the newly written asset version
     * @throws AssetHandoverPort.Failure with any code raised by {@link #snapshot(long, long)} or
     *     {@link #validateTarget(Snapshot, Target)}, plus 409 with code TRANSFER_SOURCE_CHANGED when
     *     the guarded update matched no row because the version moved under the lock
     */
    public After complete(
            long id, long version, Target target, long actor, long request, Instant time) {
        var before = snapshot(id, version);
        var after = validateTarget(before, target);
        int written =
                db.update(
                        "UPDATE fams_asset SET"
                            + " owning_organization_id=?,custody_type=?,using_organization_id=?,"
                            + "responsible_employee_id=?,department_responsible_employee_id=?,storage_warehouse_id=?,"
                            + "current_location_id=?,version=version+1,updated_by=?,updated_at=?"
                            + " WHERE id=? AND version=?",
                        after.owningOrganizationId(),
                        after.custodyType(),
                        after.usingOrganizationId(),
                        after.responsibleEmployeeId(),
                        after.departmentResponsibleEmployeeId(),
                        after.storageWarehouseId(),
                        after.currentLocationId(),
                        actor,
                        Timestamp.from(time),
                        id,
                        version);
        if (written != 1) {
            throw new AssetHandoverPort.Failure("TRANSFER_SOURCE_CHANGED", 409);
        }
        mapper.event(
                id,
                "TRANSFER_COMPLETED",
                time,
                json.writeValueAsString(
                        Map.of(
                                "requestId",
                                Long.toString(request),
                                "before",
                                before,
                                "after",
                                after)),
                actor);
        return After.of(after, version + 1);
    }
}
