package com.fams.repair;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Repository
@Profile("fams-product")
class RepairFactoryFactsRepository {
    private static final String PARTS_FILTER =
            " FROM fams_repair_factory_parts_change WHERE repair_id=? AND round_id=?";
    private static final DataClassRowMapper<Quote> QUOTE = new DataClassRowMapper<>(Quote.class);
    private static final DataClassRowMapper<Cost> COST = new DataClassRowMapper<>(Cost.class);
    private static final DataClassRowMapper<Part> PART = new DataClassRowMapper<>(Part.class);
    private static final DataClassRowMapper<Event> EVENT = new DataClassRowMapper<>(Event.class);
    private static final DataClassRowMapper<Evidence> EVIDENCE = new DataClassRowMapper<>(Evidence.class);
    private static final DataClassRowMapper<RepairReadRows.ConflictEvent> CONFLICT_EVENT =
            new DataClassRowMapper<>(RepairReadRows.ConflictEvent.class);
    private static final DataClassRowMapper<SummaryScope> SUMMARY_SCOPE = new DataClassRowMapper<>(SummaryScope.class);
    private static final DataClassRowMapper<SummaryRound> SUMMARY_ROUND = new DataClassRowMapper<>(SummaryRound.class);
    private final JdbcTemplate db;

    RepairFactoryFactsRepository(JdbcTemplate db) {
        this.db = db;
    }

    record Quote(long id, long roundId, BigDecimal amount, long createdBy, LocalDateTime createdAt,
            String evidenceIdsJson) {}

    record Cost(long roundId, BigDecimal amount, long recordedBy, LocalDateTime recordedAt,
            String evidenceIdsJson) {}

    record Part(long id, long roundId, long assetId, String partName, String beforeInfo, String afterInfo,
            LocalDateTime observedAt, LocalDateTime recordedAt, String evidenceIdsJson, long recordedBy) {}

    record Event(long id, long repairId, Long scopeId, Long roundId, String action, long beforeVersion,
            long afterVersion, long actorAccountId, String actorUsername, String actorRole, String detailJson,
            LocalDateTime recordedAt) {}

    record Evidence(String objectId, String purpose, String contentSha256, long uploaderAccountId,
            LocalDateTime recordedAt) {}

    record SummaryScope(long id, String scopeStatus, long version) {}

    record SummaryRound(long id, long roundNumber, String roundStatus, LocalDate expectedReturnDate,
            LocalDateTime dispatchedAt, LocalDateTime receivedAt, long version) {}

    SummaryScope latestScopeSummary(long repairId) {
        return db.query("""
                SELECT id, scope_status, version FROM fams_repair_factory_scope
                WHERE repair_id=? ORDER BY id DESC LIMIT 1
                """, SUMMARY_SCOPE, repairId).stream().findFirst().orElse(null);
    }

    SummaryRound latestRoundSummary(long repairId) {
        return db.query("""
                SELECT id, round_number, round_status, expected_return_date, dispatched_at, received_at, version
                FROM fams_repair_factory_round WHERE repair_id=? ORDER BY id DESC LIMIT 1
                """, SUMMARY_ROUND, repairId).stream().findFirst().orElse(null);
    }

    List<Quote> quotes(long roundId) {
        return db.query("""
                SELECT id, round_id, amount, created_by, created_at, evidence_ids_json
                FROM fams_repair_factory_quote WHERE round_id=? ORDER BY id
                """, QUOTE, roundId);
    }

    Cost cost(long roundId) {
        return db.query("""
                SELECT round_id, amount, recorded_by, recorded_at, evidence_ids_json
                FROM fams_repair_factory_cost WHERE round_id=?
                """, COST, roundId).stream().findFirst().orElse(null);
    }

    List<Part> parts(long repairId, long roundId, int size, long offset) {
        return db.query("""
                SELECT id, round_id, asset_id, part_name, before_info, after_info,
                    observed_at, recorded_at, evidence_ids_json, recorded_by
                """ + PARTS_FILTER + " ORDER BY id DESC LIMIT ? OFFSET ?", PART, repairId, roundId, size, offset);
    }

    Long partsCount(long repairId, long roundId) {
        return db.queryForObject("SELECT COUNT(*)" + PARTS_FILTER, Long.class, repairId, roundId);
    }

    List<Event> history(long repairId, int size, long offset) {
        return db.query("""
                SELECT id, repair_id, scope_id, round_id, action, before_version, after_version, actor_account_id,
                    actor_username, actor_role, detail_json, recorded_at
                FROM fams_repair_factory_event WHERE repair_id=? ORDER BY id DESC LIMIT ? OFFSET ?
                """, EVENT, repairId, size, offset);
    }

    List<Evidence> evidence(long repairId, long roundId) {
        return db.query("""
                SELECT object_id, purpose, content_sha256, uploader_account_id, recorded_at
                FROM fams_repair_factory_evidence WHERE repair_id=? AND round_id=? ORDER BY recorded_at,object_id
                """, EVIDENCE, repairId, roundId);
    }

    RepairReadRows.ConflictEvent latestNonConflictEventForShare(long repairId) {
        return db.query("""
                SELECT actor_username, occurred_at FROM fams_repair_event WHERE repair_id=?
                    AND action NOT IN ('REPAIR_FACTORY_CONFLICT_REJECTED','REPAIR_CONFLICT_REJECTED')
                ORDER BY id DESC LIMIT 1 FOR SHARE
                """, CONFLICT_EVENT, repairId).stream().findFirst().orElse(null);
    }
}
