package com.fams.loss;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fams.asset.AssetLossPort;
import com.fams.business.InitialScrapPort.LossFacts;
import com.fams.business.InitialScrapPort.Opening;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Preserves verified opening evidence in the loss domain for subsequent write-off or recovery. */
@Component
@Profile("fams-product")
@Transactional(propagation = Propagation.MANDATORY)
public class LossInitialPort {
    private static final Logger LOG = LoggerFactory.getLogger(LossInitialPort.class);
    /**
     * Result of opening an initial confirmed-loss report: the new report id plus the serialized
     * custody and confirmation snapshots that were persisted with it.
     */
    public record Confirmed(long id, String custodyJson, String confirmationJson) { }

    private final JdbcTemplate db;
    private final AssetLossPort assets;
    private final ObjectMapper json;

    LossInitialPort(JdbcTemplate db, AssetLossPort assets, ObjectMapper json) {
        this.db = db;
        this.assets = assets;
        this.json = json;
    }

    /**
     * Opens a confirmed-loss report directly from an asset-import opening row: captures the asset
     * snapshot (factory-repair source when the opening lifecycle is FACTORY_REPAIR), validates the
     * loss facts timeline, inserts the report in CONFIRMED_LOST status with a follow-up todo and a
     * review date 30 days after the business date, and writes the LOSS_INITIAL_OPENED event.
     *
     * @param opening import opening context (asset, actor, batch, row, reason and opening time)
     * @param facts verified loss facts with last-seen/confirmed timestamps and responsibility evidence
     * @param businessDate import business date used to derive the 30-day review date
     * @param timezone review timezone recorded in the event schedule detail
     * @param repair factory repair id, required when the opening lifecycle is FACTORY_REPAIR
     * @param round factory repair round id, required together with {@code repair}
     * @return the created report id with its persisted custody and confirmation JSON snapshots
     * @throws IllegalStateException with code {@code ASSET_IMPORT_INITIAL_LOSS_INVALID} if the
     *         factory references are missing, the lifecycle is unsupported or drifted from the
     *         snapshot, or the last-seen/confirmed/opening timestamps are out of order
     */
    public Confirmed open(Opening opening, LossFacts facts, LocalDate businessDate, String timezone, Long repair,
            Long round) {
        boolean factory = "FACTORY_REPAIR".equals(opening.beforeLifecycle());
        AssetLossPort.Snapshot snapshot = factory
                ? assets.factorySubmission(opening.asset(), 0) : assets.initialLossSnapshot(opening.asset());
        if (factory && (repair == null || round == null)
                || !List.of("BORROWED", "IN_STOCK", "IN_USE", "FACTORY_REPAIR").contains(opening.beforeLifecycle())
                || !opening.beforeLifecycle().equals(snapshot.lifecycle())
                || facts.lastSeenAt().isAfter(facts.confirmedAt()) || facts.confirmedAt().isAfter(opening.time())) {
            throw new IllegalStateException("ASSET_IMPORT_INITIAL_LOSS_INVALID");
        }
        var provenance = new AssetLossPort.InitialSource(opening.batch().toString(), opening.row(),
                businessDate, Long.toString(opening.actorId()));
        var factorySource = factory
                ? new AssetLossPort.FactorySource(Long.toString(repair), Long.toString(round),
                        Long.toString(opening.actorId()))
                : null;
        var custody = new AssetLossPort.StoredSource(snapshot, null, factorySource, null, provenance);
        var confirmation = new Confirmation(provenance, facts.confirmedAt(), facts.evidence());
        String custodyJson = json.writeValueAsString(custody);
        String confirmationJson = json.writeValueAsString(confirmation);
        // CHECKSTYLE.OFF: LineLength - frozen SQL/CSV literal; re-wrapping changes the value
        db.update("""
                INSERT INTO fams_loss_report(asset_id,creator_account_id,using_organization_id,responsible_employee_id,
                    shared_responsible_employee_id,asset_version,source_snapshot_json,last_seen_at,last_location,
                    circumstances,report_status,confirmed_lost_at,confirmation_snapshot_json,processor_account_id,
                    ownership_version,next_review_date,created_at,updated_at)
                VALUES (?,?,?,?,?,0,?,?,?,?,'CONFIRMED_LOST',?,?,?,1,?,?,?)
                """, opening.asset(), opening.actorId(), snapshot.usingOrganizationId(), snapshot.responsibleEmployeeId(),
        // CHECKSTYLE.ON: LineLength
                snapshot.departmentResponsibleEmployeeId(), custodyJson, facts.lastSeenAt(),
                facts.lastLocation(), opening.reason(), facts.confirmedAt(), confirmationJson,
                opening.actorId(), businessDate.plusDays(30), opening.time(), opening.time());
        long id = Objects.requireNonNull(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class));
        // CHECKSTYLE.OFF: LineLength - frozen SQL/CSV literal; re-wrapping changes the value
        db.update("""
                INSERT INTO fams_todo(pool_type,assignee_account_id,business_type,business_id,todo_type,todo_status,opened_at)
                VALUES ('WAREHOUSE_OPERATOR',?,'LOST_REPORT',?,'LOST_FOLLOW_UP','OPEN',?)
                """, opening.actorId(), id, opening.time());
        // CHECKSTYLE.ON: LineLength
        var schedule = new ReviewSchedule(provenance, businessDate.plusDays(30).toString(), timezone);
        event(id, opening.actorId(), "LOSS_INITIAL_OPENED", 0, schedule, opening.time());
        LOG.debug("Initial loss rows written for actor {} repair {}.", opening.actorId(), repair);
        return new Confirmed(id, custodyJson, confirmationJson);
    }

    /**
     * Rolls back an initial confirmed-loss report during import rollback: cancels the report only
     * while it is still untouched (CONFIRMED_LOST, version 0, not recovered), closes its follow-up
     * todo and records the LOSS_INITIAL_ROLLED_BACK event.
     *
     * @param report loss report id to cancel
     * @param asset asset id the report must still be bound to
     * @param actor account id recorded on the rollback event
     * @param time timestamp written to the report, todo and event rows
     * @throws IllegalStateException with code {@code ASSET_IMPORT_ROLLBACK_DOWNSTREAM} if the report
     *         was already modified downstream and can no longer be cancelled safely
     */
    public void cancel(long report, long asset, long actor, Instant time) {
        if (db.update("""
                UPDATE fams_loss_report SET report_status='CANCELLED',version=1,updated_at=?
                WHERE id=? AND asset_id=? AND report_status='CONFIRMED_LOST' AND version=0 AND recovered_at IS NULL
                """, time, report, asset) != 1) {
            throw new IllegalStateException("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
        }
        db.update("UPDATE fams_todo SET todo_status='CLOSED',closed_at=? WHERE business_type='LOST_REPORT'"
                + " AND business_id=? AND closed_at IS NULL", time, report);
        event(report, actor, "LOSS_INITIAL_ROLLED_BACK", 1, new Rollback(Long.toString(asset)), time);
        LOG.debug("UPDATE fams_todo closed for loss report {} asset {}.", report, asset);
    }

    private record Confirmation(AssetLossPort.InitialSource initialSource, Instant confirmedAt,
            String responsibilityEvidence) {}

    private record ReviewSchedule(@JsonUnwrapped AssetLossPort.InitialSource provenance,
            String reviewDate, String reviewTimezone) {}

    private record Rollback(String assetId) {}

    private void event(long report, long actor, String action, long version, Object detail, Instant time) {
        db.update("""
                INSERT INTO fams_loss_event(report_id,action,before_version,after_version,actor_account_id,
                    actor_username,actor_role,detail_json,occurred_at)
                SELECT ?,?,0,?,id,username,'WAREHOUSE_OPERATOR',?,? FROM fams_system_account WHERE id=?
                """, report, action, version, json.writeValueAsString(detail), time, actor);
    }
}
