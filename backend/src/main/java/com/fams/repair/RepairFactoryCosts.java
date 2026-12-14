package com.fams.repair;

import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Caller holds the repair header in its existing transaction. All financial reads are current
 * locking reads: identity revalidation can establish an older REPEATABLE_READ snapshot before that
 * lock.
 */
final class RepairFactoryCosts {
    private final JdbcTemplate db;
    private final RepairFactoryScopeRepository scopes;

    RepairFactoryCosts(JdbcTemplate db, RepairFactoryScopeRepository scopes) {
        this.db = db;
        this.scopes = scopes;
    }

    RepairFactoryScopeRepository.Scope approved(long repair) {
        return scopes.lockLatest(repair, "APPROVED");
    }

    RepairFactoryCostPolicy policy(RepairFactoryScopeRepository.Scope scope) {
        return scope == null
                ? RepairFactoryCostPolicy.parse(null, null)
                : RepairFactoryCostPolicy.parse(scope.costPolicy(),
                        scope.costLimit() == null ? null : scope.costLimit().toPlainString());
    }

    BigDecimal total(long repair) {
        return db
                .queryForList(
                        "SELECT actual_cost FROM fams_repair_factory_round WHERE repair_id=? FOR"
                            + " UPDATE",
                        BigDecimal.class, repair)
                .stream()
                .filter(Objects::nonNull)
                .reduce(new BigDecimal("0.00"), BigDecimal::add);
    }

    long unassessed(long repair) {
        return db.queryForList(
                        "SELECT id FROM fams_repair_factory_round WHERE repair_id=? AND"
                            + " round_status='RECEIVED' AND actual_cost IS NULL FOR UPDATE",
                        Long.class, repair)
                .size();
    }

    boolean blocked(long repair) {
        return unassessed(repair) != 0 || !policy(approved(repair)).covers(total(repair));
    }

    record Basis(String confirmedTotal, long unassessedCount, long confirmedRoundCount, String latestQuoteId) {}

    Basis basis(long repair) {
        String confirmedTotal = total(repair).toPlainString();
        long unassessedCount = unassessed(repair);
        long confirmedRoundCount = db.queryForList("""
                SELECT id FROM fams_repair_factory_round WHERE repair_id=? AND actual_cost IS NOT NULL FOR UPDATE
                """, Long.class, repair).size();
        var quotes = db.queryForList("""
                SELECT q.id FROM fams_repair_factory_quote q
                JOIN fams_repair_factory_round r ON r.id=q.round_id WHERE r.repair_id=?
                ORDER BY q.id DESC LIMIT 1 FOR UPDATE
                """, Long.class, repair);
        return new Basis(confirmedTotal, unassessedCount, confirmedRoundCount,
                quotes.isEmpty() ? "0" : quotes.getFirst().toString());
    }

    RepairViews.FactoryCostSummary summary(long repair) {
        var policy = policy(approved(repair));
        var result = basis(repair);
        return new RepairViews.FactoryCostSummary(
                result.confirmedTotal(),
                result.unassessedCount(),
                result.confirmedRoundCount(),
                result.latestQuoteId(),
                policy.mode(),
                policy.limit() == null ? null : policy.limit().toPlainString(),
                !policy.covers(total(repair)),
                blocked(repair));
    }

    RepairFactoryScopeRepository.Scope dispatchScope(long repair, RepairFactoryRoundRepository.Round round) {
        var scope = approved(repair);
        if (scope == null || blocked(repair)) {
            throw new RepairFailure(409, "REPAIR_FACTORY_COST_SCOPE_REQUIRED");
        }
        var policy = policy(scope);
        var quotes =
                db.queryForList(
                        "SELECT amount FROM fams_repair_factory_quote WHERE round_id=?"
                                + " ORDER BY id DESC LIMIT 1 FOR UPDATE",
                        BigDecimal.class, round.id());
        if ("LIMITED".equals(policy.mode()) && quotes.isEmpty()) {
            throw new RepairFailure(409, "REPAIR_FACTORY_QUOTE_REQUIRED");
        }
        BigDecimal current = round.actualCost() == null ? BigDecimal.ZERO : round.actualCost();
        BigDecimal projected =
                quotes.isEmpty() ? current : quotes.getFirst();
        if (!policy.covers(total(repair).subtract(current).add(projected))) {
            throw new RepairFailure(409, "REPAIR_FACTORY_COST_SCOPE_REQUIRED");
        }
        return scope;
    }
}
