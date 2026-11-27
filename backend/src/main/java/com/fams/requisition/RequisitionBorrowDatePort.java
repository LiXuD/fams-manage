package com.fams.requisition;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;

/** The requisition domain owns a separately approved change to an outstanding borrow due date. */
@Component
@Profile("fams-product")
@Transactional(propagation = Propagation.MANDATORY)
public class RequisitionBorrowDatePort implements com.fams.business.BorrowRequestDatePort {
    private static final Logger LOG = LoggerFactory.getLogger(RequisitionBorrowDatePort.class);

    private static final DataClassRowMapper<BorrowRequestSnapshot> SNAPSHOT =
            new DataClassRowMapper<>(BorrowRequestSnapshot.class);

    private final JdbcTemplate db;

    RequisitionBorrowDatePort(JdbcTemplate db) { this.db = db; }

    public com.fams.business.BorrowRequestDatePort.BorrowRequestChoicePage eligible(
            long account, boolean administrator, boolean warehouse, int page, int size) {
        LOG.debug("Listing eligible BORROW requests account={} admin={} warehouse={} page={} size={}",
                account, administrator, warehouse, page, size);
        String scope = administrator ? "1=1" : "r.creator_account_id=?"
                + (warehouse ? " OR EXISTS (SELECT 1 FROM fams_requisition_ownership o WHERE o.request_id=r.id"
                        + " AND o.processor_account_id=? AND o.archived_at IS NULL)" : "");
        String from = " FROM fams_requisition r WHERE r.request_type='BORROW' AND r.request_status IN"
                + " ('WAITING_WAREHOUSE_CLAIM','WAREHOUSE_PROCESSING','WAITING_HANDOVER') AND (" + scope + ")";
        var args = new java.util.ArrayList<Object>();
        if (!administrator) {
            args.add(account);
            if (warehouse) { args.add(account); }
        }
        long total = java.util.Objects.requireNonNull(
                db.queryForObject("SELECT COUNT(*)" + from, Long.class, args.toArray()), "BORROW_COUNT_MISSING");
        args.add(size);
        args.add((page - 1) * size);
        var rows = db.query("SELECT r.id,r.version,r.expected_return_date,r.request_status" + from
                        + " ORDER BY r.id DESC LIMIT ? OFFSET ?",
                (row, rowNum) -> new BorrowRequestChoice(row.getString("id"), row.getLong("version"),
                        row.getString("expected_return_date"), row.getString("request_status")), args.toArray());
        return new BorrowRequestChoicePage(rows, total, page, size);
    }

    public BorrowRequestSnapshot outstanding(long id) {
        var row = snapshot(id);
        if (!java.util.List.of("WAITING_WAREHOUSE_CLAIM", "WAREHOUSE_PROCESSING", "WAITING_HANDOVER")
                        .contains(row.requestStatus())) {
            throw new IllegalStateException("LOAN_TARGET_CLOSED");
        }
        return row;
    }

    public BorrowRequestSnapshot snapshot(long id) {
        LOG.debug("Locking fams_requisition FOR UPDATE id={}", id);
        var rows = db.query("""
                SELECT creator_account_id,request_type,request_status,expected_return_date,parameter_snapshot_json,version
                FROM fams_requisition WHERE id=? FOR UPDATE
                """, SNAPSHOT, id);
        if (rows.isEmpty()) { throw new IllegalStateException("LOAN_TARGET_NOT_FOUND"); }
        var row = rows.getFirst();
        if (!"BORROW".equals(row.requestType())) {
            throw new IllegalStateException("LOAN_TARGET_CLOSED");
        }
        return row;
    }

    public void extend(long id, long version, LocalDate due, Instant time) {
        var row = outstanding(id);
        if (row.version() != version) {
            throw new IllegalStateException("LOAN_TARGET_CHANGED");
        }
        db.update("UPDATE fams_requisition SET expected_return_date=?,updated_at=?,version=version+1"
                + " WHERE id=? AND version=?", due, Timestamp.from(time), id, version);
        LOG.debug("Extended fams_requisition id={} expected_return_date={} at version={}", id, due, version);
    }
}
