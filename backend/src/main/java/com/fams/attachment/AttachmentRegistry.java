package com.fams.attachment;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

/** Internal persistence boundary; business authorization must precede registration. No public route exists here. */
@Service
@Profile("fams-product")
public class AttachmentRegistry {
    private static final long MIB = 1024L * 1024;
    private static final long IMAGE_LIMIT = 10 * MIB;
    private static final long PDF_LIMIT = 20 * MIB;
    private static final long SCOPE_LIMIT = 50 * MIB;
    private static final int MAX_IMAGES = 9;
    private static final int MAX_PDFS = 5;

    private record Usage(long images, long pdfs, long bytes) {}

    private final JdbcTemplate db;
    private final Clock clock;

    public AttachmentRegistry(JdbcTemplate db, Clock clock) { this.db = db;
    this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void auditUpload(long actorId, UUID requestId, String businessType, long businessId,
            long version, AttachmentIntake.QuarantinedAttachment attachment) {
        db.update("INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,resource_type,"
                + "resource_id,before_version,after_version,occurred_at,detail_json) "
                + "VALUES (?,?,'WAREHOUSE_OPERATOR','ATTACHMENT_UPLOADED',?,?,?,?,?,"
                + "JSON_OBJECT('objectId',?,'contentSha256',?,'sizeBytes',?,'scanStatus',?))",
                requestId.toString(), actorId, businessType, businessId, version, version + 1, Instant.now(clock),
                attachment.file().id().toString(), attachment.file().sha256(), attachment.file().size(),
                attachment.scanResult().name());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void auditCorrection(long actorId, UUID requestId, String businessType, long businessId,
            long version, AttachmentIntake.QuarantinedAttachment attachment, UUID previousObjectId, String reason) {
        db.update("INSERT INTO fams_audit_event (request_id,actor_account_id,actor_role,action,resource_type,"
                + "resource_id,before_version,after_version,occurred_at,detail_json) "
                + "VALUES (?,?,'WAREHOUSE_OPERATOR','ATTACHMENT_CORRECTED',?,?,?,?,?,"
                + "JSON_OBJECT('objectId',?,'previousObjectId',?,'reason',?,'contentSha256',?,'scanStatus',?))",
                requestId.toString(), actorId, businessType, businessId, version, version + 1, Instant.now(clock),
                attachment.file().id().toString(), previousObjectId.toString(), reason,
                attachment.file().sha256(), attachment.scanResult().name());
    }

    /** Caller authorizes the current business version; correction never updates the original record. */
    @Transactional
    public void registerCorrection(String businessType, long businessId, long businessVersion, long uploaderId,
            String filename, AttachmentIntake.QuarantinedAttachment attachment, UUID previousObjectId, String reason) {
        if (previousObjectId == null || reason == null || reason.isBlank() || reason.length() > 500) {
            throw new IllegalArgumentException("Correction requires an original attachment and a reason");
        }
        db.update("INSERT INTO fams_attachment_scope (business_type,business_id) VALUES (?,?) "
                + "ON DUPLICATE KEY UPDATE business_id=VALUES(business_id)", businessType, businessId);
        var original = db.queryForList("SELECT object_id FROM fams_attachment WHERE object_id=? "
                + "AND business_type=? AND business_id=? AND deleted_at IS NULL FOR UPDATE",
                String.class, previousObjectId.toString(), businessType, businessId);
        if (original.isEmpty()) { throw new IllegalArgumentException("Original attachment does not belong to this business"); }
        if (!db.queryForList("SELECT object_id FROM fams_attachment_revision WHERE previous_object_id=? FOR UPDATE",
                String.class, previousObjectId.toString()).isEmpty()) {
            throw new IllegalArgumentException("Correct the latest attachment version");
        }
        var previous = db.queryForList("SELECT revision_number FROM fams_attachment_revision WHERE object_id=? FOR UPDATE",
                Integer.class, previousObjectId.toString());
        int revision = previous.isEmpty() ? 2 : previous.getFirst() + 1;
        register(businessType, businessId, businessVersion, uploaderId, filename, attachment);
        db.update("INSERT INTO fams_attachment_revision (object_id,previous_object_id,revision_number,correction_reason) "
                + "VALUES (?,?,?,?)", attachment.file().id().toString(), previousObjectId.toString(), revision, reason.trim());
    }

    @Transactional
    public void register(String businessType, long businessId, long businessVersion, long uploaderId,
            String filename, AttachmentIntake.QuarantinedAttachment attachment) {
        validateMetadata(businessType, businessId, businessVersion, uploaderId, filename);
        var file = attachment.file();
        validateContent(attachment);
        // The upsert locks even a previously absent scope until this transaction completes.
        db.update("INSERT INTO fams_attachment_scope (business_type,business_id) VALUES (?,?) "
                + "ON DUPLICATE KEY UPDATE business_id=VALUES(business_id)", businessType, businessId);
        var usage = Objects.requireNonNull(db.queryForObject("""
                SELECT COALESCE(SUM(file_format <> 'PDF'),0) images,
                       COALESCE(SUM(file_format = 'PDF'),0) pdfs,COALESCE(SUM(size_bytes),0) bytes
                FROM fams_attachment WHERE business_type=? AND business_id=? AND deleted_at IS NULL FOR UPDATE
                """, (rs, rowNum) -> new Usage(rs.getLong("images"), rs.getLong("pdfs"), rs.getLong("bytes")),
                businessType, businessId));
        requireCapacity(usage, attachment.format().image(), file.size());
        db.update("INSERT INTO fams_attachment (object_id,business_type,business_id,original_filename,"
                + "content_type,file_format,size_bytes,content_sha256,scan_status,uploader_account_id,"
                + "business_version,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)", file.id().toString(),
                businessType, businessId, filename, attachment.format().mime(), attachment.format().name(),
                file.size(), file.sha256(), attachment.scanResult().name(), uploaderId, businessVersion,
                Instant.now(clock));
    }

    private static void validateMetadata(String businessType, long businessId, long businessVersion,
            long uploaderId, String filename) {
        if (businessType == null || businessType.isBlank() || businessType.length() > 40 || businessId <= 0
                || businessVersion < 0 || uploaderId <= 0 || filename == null || filename.isBlank()
                || filename.length() > 255 || filename.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Attachment registration metadata is invalid");
        }
    }

    private static void validateContent(AttachmentIntake.QuarantinedAttachment attachment) {
        var file = attachment.file();
        long limit = attachment.format().image() ? IMAGE_LIMIT : PDF_LIMIT;
        if (file.size() <= 0 || file.size() > limit || !file.sha256().matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Attachment content metadata is invalid");
        }
    }

    private static void requireCapacity(Usage usage, boolean image, long incomingBytes) {
        boolean countExceeded = image ? usage.images() >= MAX_IMAGES : usage.pdfs() >= MAX_PDFS;
        if (countExceeded || usage.bytes() > SCOPE_LIMIT - incomingBytes) {
            throw new IllegalArgumentException("Attachment business quota exceeded");
        }
    }
}
