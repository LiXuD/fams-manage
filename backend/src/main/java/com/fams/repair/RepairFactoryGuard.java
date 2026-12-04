package com.fams.repair;

import com.fams.asset.AssetFactoryRepairPort;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;

/** Repair-owned facts only; no dependency back to either repair application service. */
@Component
@Profile("fams-product")
@Transactional(propagation = Propagation.MANDATORY)
public class RepairFactoryGuard {
    private final JdbcTemplate db;
    private final RepairFactoryFactsRepository facts;
    private final RepairFactoryScopeRepository scopes;
    private final RepairFactoryRoundRepository rounds;
    private final AssetFactoryRepairPort assets;

    public RepairFactoryGuard(JdbcTemplate db, RepairFactoryFactsRepository facts, RepairFactoryScopeRepository scopes,
            RepairFactoryRoundRepository rounds, AssetFactoryRepairPort assets) {
        this.db = db;
        this.facts = facts;
        this.scopes = scopes;
        this.rounds = rounds;
        this.assets = assets;
    }

    public RepairFactoryRoundRepository.Round active(long repair) {
        return rounds.lockActive(repair);
    }

    public boolean blocked(long repair) {
        return new RepairFactoryCosts(db, scopes).blocked(repair)
                || active(repair) != null
                || !db.queryForList(
                                "SELECT id FROM fams_repair_factory_scope WHERE repair_id=? AND"
                                        + " scope_status='PENDING' FOR UPDATE",
                                Long.class, repair)
                        .isEmpty();
    }

    public void requireInternal(long repair) {
        if (blocked(repair)) {
            throw new RepairFailure(409, "REPAIR_FACTORY_FOLLOWUP_OPEN");
        }
    }

    /** The common repair timeline is visible more widely than the private factory detail. */
    public RepairViews.FactorySummary summary(long repair) {
        var round = facts.latestRoundSummary(repair);
        var scope = facts.latestScopeSummary(repair);
        if (round == null && scope == null) {
            return null;
        }
        var scopeSummary = scope == null ? null
                : new RepairViews.FactoryScope(Long.toString(scope.id()), scope.scopeStatus(), scope.version());
        var roundSummary = round == null ? null
                : new RepairViews.FactoryRound(Long.toString(round.id()), round.roundNumber(), round.roundStatus(),
                        round.expectedReturnDate().toString(), RepairViews.timeValue(round.dispatchedAt()),
                        RepairViews.timeValue(round.receivedAt()), round.version());
        long dispatches = Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_repair_factory_round WHERE repair_id=? AND dispatched_at IS NOT NULL",
                Long.class, repair));
        return new RepairViews.FactorySummary(scopeSummary, roundSummary, dispatches, blocked(repair));
    }

    public boolean dispatchedIdentity(long repairId, long assetId, long assetVersion) {
        var round = active(repairId);
        if (round == null || !"DISPATCHED".equals(round.roundStatus())) {
            return false;
        }
        var current =
                assets.snapshot(
                        assetId,
                        assetVersion,
                        "FACTORY_REPAIR");
        assets.requireOriginal(current, round.originalIdentityJson());
        return true;
    }

    public Instant latestPhysicalTime(long id, LocalDateTime acceptedAt) {
        var recollections = db.queryForList("""
                SELECT r.occurred_at FROM fams_repair_return_recollection r
                JOIN fams_repair_return_handover h ON h.id=r.handover_id
                WHERE h.repair_id=? ORDER BY h.id DESC LIMIT 1
                """, LocalDateTime.class, id);
        var handling = db.queryForList(
                "SELECT occurred_at FROM fams_repair_physical_handling WHERE repair_id=?", LocalDateTime.class, id);
        // Actual handling facts precede the server's recording timestamp in the existing model.
        var latest = !recollections.isEmpty()
                ? recollections.getFirst()
                : handling.isEmpty() ? acceptedAt : handling.getFirst();
        var receipts = db.queryForList("""
                SELECT received_at FROM fams_repair_factory_round WHERE repair_id=? AND round_status='RECEIVED'
                ORDER BY received_at DESC,id DESC LIMIT 1
                """, LocalDateTime.class, id);
        if (!receipts.isEmpty() && (latest == null || receipts.getFirst().isAfter(latest))) {
            latest = receipts.getFirst();
        }
        return latest == null ? null : latest.toInstant(ZoneOffset.UTC);
    }
}
