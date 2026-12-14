package com.fams.attachment;

import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Caller holds the uploader account lock throughout replay lookup and registration. */
@Component
@Profile("fams-product")
public final class AttachmentUploadKeys {
    public static final class Replay extends RuntimeException {
        private final AttachmentIntake.QuarantinedAttachment attachment;
        Replay(AttachmentIntake.QuarantinedAttachment attachment) { this.attachment = attachment; }
        public AttachmentIntake.QuarantinedAttachment attachment() { return attachment; }
    }
    record UploadReceipt(String objectId, String businessType, long businessId, long expectedBusinessVersion,
            String originalFilename, String contentType, String contentSha256, long sizeBytes, String fileFormat,
            String scanStatus, String previousObjectId, String correctionReason) {}

    private static final DataClassRowMapper<UploadReceipt> RECEIPT_ROW = new DataClassRowMapper<>(UploadReceipt.class);

    private final JdbcTemplate db;
    public AttachmentUploadKeys(JdbcTemplate db) { this.db = db; }

    public boolean exists(long actorId, String key) {
        return !db.queryForList("SELECT object_id FROM fams_attachment_upload_key "
                + "WHERE uploader_account_id=? AND idempotency_key=?", String.class, actorId, key).isEmpty();
    }

    public void replay(long actorId, String key, String businessType, long businessId, long version,
            String filename, String mime, AttachmentIntake.QuarantinedAttachment incoming) {
        replay(actorId, key, businessType, businessId, version, filename, mime, incoming, null, null);
    }

    public void replay(long actorId, String key, String businessType, long businessId, long version,
            String filename, String mime, AttachmentIntake.QuarantinedAttachment incoming,
            UUID previousObjectId, String correctionReason) {
        var rows = db.query("""
                SELECT a.object_id,a.business_type,a.business_id,k.expected_business_version,a.original_filename,
                       a.content_type,a.content_sha256,a.size_bytes,a.file_format,a.scan_status,
                       r.previous_object_id,r.correction_reason
                FROM fams_attachment_upload_key k JOIN fams_attachment a ON a.object_id=k.object_id
                LEFT JOIN fams_attachment_revision r ON r.object_id=a.object_id
                WHERE k.uploader_account_id=? AND k.idempotency_key=? FOR UPDATE
                """, RECEIPT_ROW, actorId, key);
        if (rows.isEmpty()) { return; }
        var row = rows.getFirst();
        if (!java.util.Objects.equals(previousObjectId == null ? null : previousObjectId.toString(),
                    row.previousObjectId())
                || !java.util.Objects.equals(correctionReason, row.correctionReason())
                || !businessType.equals(row.businessType())
                || businessId != row.businessId()
                || version != row.expectedBusinessVersion()
                || !filename.equals(row.originalFilename()) || !mime.equals(row.contentType())
                || !incoming.file().sha256().equals(row.contentSha256())
                || incoming.file().size() != row.sizeBytes()) {
            throw new AttachmentUploadConflict();
        }
        throw new Replay(new AttachmentIntake.QuarantinedAttachment(
                new AttachmentStorage.StoredFile(UUID.fromString(row.objectId()),
                    row.sizeBytes(), row.contentSha256()),
                AttachmentFormat.valueOf(row.fileFormat()),
                MalwareScanner.Result.valueOf(row.scanStatus())));
    }

    public void save(long actorId, String key, long version, UUID objectId) {
        db.update("INSERT INTO fams_attachment_upload_key "
                + "(uploader_account_id,idempotency_key,object_id,expected_business_version) VALUES (?,?,?,?)",
                actorId, key, objectId.toString(), version);
    }
}
