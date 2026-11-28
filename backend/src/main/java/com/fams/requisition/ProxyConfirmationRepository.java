package com.fams.requisition;

import com.fams.proxy.ProxyViews.ConfirmationRow;
import java.util.List;
import java.util.Objects;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Repository;

/** Persisted confirmation, access and frozen evidence facts. */
@Repository
@Profile("fams-product")
class ProxyConfirmationRepository {
    record AttachmentState(String businessType, long businessId, String confirmationStatus,
            long creatorAccountId, long version) {}
    record StoredReply(String payloadSha256, String responseBodyJson) {}
    record Evidence(String objectId, String contentSha256, long sizeBytes, String originalFilename,
            long businessVersion, long uploaderAccountId, String createdAt, String scanStatus) {}

    private static final String CONFIRMATION_COLUMNS = """
                SELECT
                id,business_type,business_id,item_id,
                business_snapshot_json,evidence_metadata_json,confirmation_status,version,
                previous_confirmation_id,observed_asset_code,actual_signer,actual_received_at,
                cannot_confirm_reason,contact_record,delegated_receipt,delegation_relationship,
                delegation_basis,evidence_kind,collection_method,manual_reason,
                evidence_snapshot_json,creator_account_id,submitted_at,approver_account_id,
                decision_reason,decided_at,executor_account_id,executed_at,
                execution_result_json,created_at,updated_at
                FROM fams_proxy_confirmation
                """;
    private static final String SUPPORTED = " business_type IN ('REQUISITION','TRANSFER','REPAIR')";
    private static final String ATTACHMENT_COLUMNS = """
                SELECT business_type,business_id,confirmation_status,creator_account_id,version
                FROM fams_proxy_confirmation
                """;
    private static final RowMapper<ConfirmationRow> CONFIRMATION = (rs, index) -> new ConfirmationRow(
            rs.getLong("id"),
            rs.getString("business_type"),
            rs.getLong("business_id"),
            rs.getLong("item_id"),
            rs.getString("business_snapshot_json"),
            rs.getString("evidence_metadata_json"),
            rs.getString("confirmation_status"),
            rs.getLong("version"),
            rs.getObject("previous_confirmation_id", Long.class),
            rs.getString("observed_asset_code"),
            rs.getString("actual_signer"),
            JdbcUtils.getResultSetValue(rs, rs.findColumn("actual_received_at")),
            rs.getString("cannot_confirm_reason"),
            rs.getString("contact_record"),
            rs.getObject("delegated_receipt", Boolean.class),
            rs.getString("delegation_relationship"),
            rs.getString("delegation_basis"),
            rs.getString("evidence_kind"),
            rs.getString("collection_method"),
            rs.getString("manual_reason"),
            rs.getString("evidence_snapshot_json"),
            rs.getLong("creator_account_id"),
            JdbcUtils.getResultSetValue(rs, rs.findColumn("submitted_at")),
            rs.getObject("approver_account_id", Long.class),
            rs.getString("decision_reason"),
            JdbcUtils.getResultSetValue(rs, rs.findColumn("decided_at")),
            rs.getObject("executor_account_id", Long.class),
            JdbcUtils.getResultSetValue(rs, rs.findColumn("executed_at")),
            rs.getString("execution_result_json"),
            JdbcUtils.getResultSetValue(rs, rs.findColumn("created_at")),
            JdbcUtils.getResultSetValue(rs, rs.findColumn("updated_at")));
    private static final DataClassRowMapper<AttachmentState> ATTACHMENT =
            new DataClassRowMapper<>(AttachmentState.class);
    private static final DataClassRowMapper<StoredReply> REPLY = new DataClassRowMapper<>(StoredReply.class);

    private final JdbcTemplate db;

    ProxyConfirmationRepository(JdbcTemplate db) {
        this.db = db;
    }

    List<ConfirmationRow> page(String predicate, int size, int offset) {
        return db.query(CONFIRMATION_COLUMNS + " WHERE " + predicate + " ORDER BY id DESC LIMIT ? OFFSET ?",
                CONFIRMATION, size, offset);
    }

    ConfirmationRow find(long id, boolean lock) {
        return db.query(CONFIRMATION_COLUMNS + " WHERE id=? AND" + SUPPORTED + (lock ? " FOR UPDATE" : ""),
                CONFIRMATION, id).stream().findFirst().orElse(null);
    }

    AttachmentState attachmentHint(long id) {
        return db.query(ATTACHMENT_COLUMNS + " WHERE id=? AND" + SUPPORTED, ATTACHMENT, id)
                .stream().findFirst().orElse(null);
    }

    AttachmentState attachmentState(long id, boolean lock) {
        return Objects.requireNonNull(db.queryForObject(
                ATTACHMENT_COLUMNS + " WHERE id=?" + (lock ? " FOR UPDATE" : ""), ATTACHMENT, id));
    }

    StoredReply lockReply(long actorId, String operation, String key) {
        return db.query("""
                SELECT payload_sha256,response_body_json FROM fams_idempotency_record
                WHERE actor_account_id=? AND operation_id=? AND idempotency_key=?
                  AND expires_at>CURRENT_TIMESTAMP(3) FOR UPDATE
                """, REPLY, actorId, operation, key).stream().findFirst().orElse(null);
    }

    List<Evidence> lockEvidence(long id) {
        return db.query("""
                SELECT a.object_id,a.content_sha256,a.size_bytes,a.original_filename,a.business_version,
                       a.uploader_account_id,a.created_at,a.scan_status
                FROM fams_attachment a
                WHERE a.business_type='PROXY_CONFIRMATION' AND a.business_id=? AND a.deleted_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM fams_attachment_revision r WHERE r.previous_object_id=a.object_id)
                ORDER BY a.object_id FOR UPDATE
                """, (rs, index) -> new Evidence(rs.getString("object_id"), rs.getString("content_sha256"),
                rs.getLong("size_bytes"), rs.getString("original_filename"), rs.getLong("business_version"),
                rs.getLong("uploader_account_id"),
                Objects.toString(JdbcUtils.getResultSetValue(rs, rs.findColumn("created_at")), null),
                rs.getString("scan_status")), id);
    }
}
