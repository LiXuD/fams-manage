package com.fams.reminder;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@Profile("fams-product")
class MessageReadRepository {
    record MessageRow(String messageKind, long id, String businessType, long businessId, Long parentBusinessId,
            String parentBusinessType, String stage, String objectStage, String poolType, Long assigneeAccountId,
            LocalDateTime moment, LocalDateTime deadlineAt) {}

    private static final DataClassRowMapper<MessageRow> MESSAGE = new DataClassRowMapper<>(MessageRow.class);
    private final JdbcTemplate db;

    MessageReadRepository(JdbcTemplate db) {
        this.db = db;
    }

    List<MessageRow> page(String scopedSource, List<Object> paginationArgs) {
        return db.query("""
                SELECT m.message_kind,m.id,m.business_type,m.business_id,m.stage,m.object_stage,
                    m.pool_type,m.assignee_account_id,m.moment,m.deadline_at,
                    COALESCE(allocation.request_id, transfer.request_id, factory.repair_id, opinion.repair_id,
                        extension.loan_id, extension.request_id, change_row.business_id) parent_business_id,
                    CASE WHEN extension.loan_id IS NOT NULL THEN 'LOAN'
                         WHEN extension.request_id IS NOT NULL THEN 'REQUISITION'
                         ELSE change_row.business_type END parent_business_type
                FROM (
                """ + scopedSource + """
                ) m
                LEFT JOIN fams_requisition_allocation allocation
                    ON m.business_type='REQUISITION_ALLOCATION' AND allocation.id=m.business_id
                LEFT JOIN fams_transfer_item transfer
                    ON m.business_type='TRANSFER_ITEM' AND transfer.id=m.business_id
                LEFT JOIN fams_repair_factory_round factory
                    ON m.business_type='REPAIR_FACTORY_ROUND' AND factory.id=m.business_id
                LEFT JOIN fams_repair_opinion opinion
                    ON m.business_type='REPAIR_OPINION' AND opinion.id=m.business_id
                LEFT JOIN fams_item_target_change change_row
                    ON m.business_type='ITEM_TARGET_CHANGE' AND change_row.id=m.business_id
                LEFT JOIN fams_loan_extension extension
                    ON m.business_type='LOAN_EXTENSION' AND extension.id=m.business_id
                ORDER BY m.moment DESC,m.id DESC,m.message_kind LIMIT ? OFFSET ?
                """, MESSAGE, paginationArgs.toArray());
    }
}
