package com.fams.repair;

import com.fams.auth.RequisitionActorContext.Current;
import com.fams.loan.LoanReturnRepairPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/** Shared storage for repair and factory commands. Callers own transaction and replay checks. */
final class RepairWorkflowWrites {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Clock clock;

    RepairWorkflowWrites(JdbcTemplate db, ObjectMapper json, Clock clock) {
        this.db = db;
        this.json = json;
        this.clock = clock;
    }

    long insertReturnedRepair(LoanReturnRepairPort.Context source, Current current,
            RepairInput.ReturnSourceSubmission input, String asset, String zone) {
        db.update("""
                INSERT INTO fams_repair_request
                    (asset_id,creator_account_id,asset_version,source_snapshot_json,timezone_id,fault,impact,occurred_at,
                     processor_account_id,created_at,updated_at,first_execution_parameter_snapshot_json)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, source.assetId(), current.id(), input.assetVersion(), asset, zone, input.fault().strip(),
                input.impact(), source.inspectedAt(), source.processorAccountId(),
                clock.instant().truncatedTo(ChronoUnit.MILLIS), clock.instant().truncatedTo(ChronoUnit.MILLIS),
                source.parametersJson());
        return Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
    }

    void insertApprovalDecision(long id, long version, RepairInput.Decision input, String frozen,
            String publicReason, Current current) {
        db.update("""
                INSERT INTO fams_repair_decision
                    (repair_id,before_version,after_version,result,allowed_method,snapshot_json,reason,
                     actor_account_id,recorded_at)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, id, version, version + 1, input.result(), input.allowedMethod(), frozen, publicReason,
                current.id(), clock.instant().truncatedTo(ChronoUnit.MILLIS));
    }

    void receipt(Current current, String operation, UUID key, String fingerprint, long id, Object result) {
        db.update("""
                INSERT INTO fams_repair_receipt(actor_account_id,operation,request_id,repair_id,
                    payload_sha256,response_json,created_at) VALUES (?,?,?,?,?,?,?)
                """, current.id(), operation, key.toString(), id, fingerprint, json.writeValueAsString(result),
                clock.instant().truncatedTo(ChronoUnit.MILLIS));
    }

    void todo(long id, String type, String pool, Long owner) {
        db.update("""
                INSERT INTO fams_todo(pool_type,assignee_account_id,business_type,business_id,todo_type,todo_status,opened_at)
                VALUES (?,?,'REPAIR',?,?,'OPEN',?)
                """, pool, owner, id, type, clock.instant().truncatedTo(ChronoUnit.MILLIS));
    }
}
