package com.fams.attachment;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

/**
 * Owning-domain callers authorize and lock their aggregate before inspecting or discarding its
 * scope.
 */
@Component
@Profile("fams-product")
@ConditionalOnProperty(name = "fams.attachments.quarantine-root")
@Transactional(propagation = Propagation.MANDATORY)
public class AttachmentEvidencePort {
    private final JdbcTemplate db;
    private final Clock clock;
    private final AttachmentStorage storage;
    private final AttachmentGrantSigner grants;

    public AttachmentEvidencePort(
            JdbcTemplate db,
            Clock clock,
            AttachmentStorage storage,
            @org.springframework.beans.factory.annotation.Value(
                            "${fams.security.idempotency-hmac-key}")
                    String secret) {
        this.db = db;
        this.clock = clock;
        this.storage = storage;
        this.grants = new AttachmentGrantSigner(secret, clock);
    }

    /**
     * Typed envelope of the list() projection; components mirror the SQL aliases. createdAt
     * keeps the raw JDBC value (DATETIME(3) surfaces as Timestamp or LocalDateTime depending
     * on the driver) so every domain projection stays driver-agnostic, exactly as before.
     */
    public record Metadata(
            String objectId,
            String filename,
            String contentType,
            long sizeBytes,
            String scanStatus,
            long businessVersion,
            Object createdAt) {
    }

    private record ReadMetadata(String filename, String contentType, long sizeBytes, String sha256, String scanStatus) {}

    private record DiscardCandidate(String objectId, long businessVersion) {}

    public java.util.List<Metadata> list(String type, long scope) {
        return db.query("""
                SELECT object_id,original_filename,content_type,size_bytes,scan_status,business_version,created_at
                FROM fams_attachment WHERE business_type=? AND business_id=? AND deleted_at IS NULL
                ORDER BY created_at,object_id
                """,
                (rs, rowNum) -> new Metadata(rs.getString("object_id"), rs.getString("original_filename"),
                        rs.getString("content_type"), rs.getLong("size_bytes"), rs.getString("scan_status"),
                        rs.getLong("business_version"), JdbcUtils.getResultSetValue(rs, rs.findColumn("created_at"))),
                type, scope);
    }

    public AttachmentGrantSigner.Grant grant(
            String type, long scope, AttachmentGrantSigner.Identity identity) {
        metadata(type, scope, identity.objectId());
        return grants.issue(identity);
    }

    public AttachmentReadService.Content read(
            String type, long scope, AttachmentGrantSigner.Identity identity, String token)
            throws java.io.IOException {
        grants.verify(token, identity);
        var row = metadata(type, scope, identity.objectId());
        try (var content = storage.open(identity.objectId())) {
            byte[] bytes = content.readNBytes((int) LocalAttachmentStorage.MAX_FILE_BYTES + 1);
            String hash;
            try {
                hash =
                        java.util.HexFormat.of()
                                .formatHex(
                                        java.security.MessageDigest.getInstance("SHA-256")
                                                .digest(bytes));
            } catch (java.security.NoSuchAlgorithmException error) {
                throw new IllegalStateException(error);
            }
            if (bytes.length != row.sizeBytes()
                    || !hash.equals(row.sha256())) {
                throw new AttachmentAccessFailure(409, "ATTACHMENT_CONTENT_CHANGED");
            }
            return new AttachmentReadService.Content(
                    row.filename(),
                    row.contentType(),
                    bytes);
        }
    }

    private ReadMetadata metadata(String type, long scope, UUID object) {
        var rows = db.query("""
                SELECT original_filename,content_type,size_bytes,content_sha256,scan_status
                FROM fams_attachment WHERE business_type=? AND business_id=? AND object_id=?
                  AND deleted_at IS NULL FOR UPDATE
                """,
                (rs, rowNum) -> new ReadMetadata(rs.getString("original_filename"), rs.getString("content_type"),
                        rs.getLong("size_bytes"), rs.getString("content_sha256"), rs.getString("scan_status")),
                type, scope, object.toString());
        if (rows.isEmpty()) {
            throw new AttachmentAccessFailure(404, "ATTACHMENT_NOT_FOUND");
        }
        if (!"CLEAN".equals(rows.getFirst().scanStatus())) {
            throw new AttachmentAccessFailure(409, "ATTACHMENT_NOT_CLEAN");
        }
        return rows.getFirst();
    }

    public boolean clean(String type, long scope, long uploader, UUID objectId) {
        Long count =
                db.queryForObject(
                        "SELECT COUNT(*) FROM fams_attachment WHERE business_type=? AND"
                                + " business_id=? AND uploader_account_id=? AND object_id=? AND"
                                + " deleted_at IS NULL AND scan_status='CLEAN'",
                        Long.class,
                        type,
                        scope,
                        uploader,
                        objectId.toString());
        return count != null && count == 1;
    }

    public void discard(String type, long scope, String reason) {
        if (!"INVENTORY_EVENT".equals(type)
                || !java.util.List.of("EVENT_EXPIRED", "UPLOAD_ABANDONED").contains(reason)) {
            throw new IllegalArgumentException("Unsupported evidence disposal");
        }
        db.queryForList(
                "SELECT business_id FROM fams_attachment_scope WHERE business_type=? AND"
                        + " business_id=? FOR UPDATE",
                Long.class, type,
                scope);
        var rows = db.query("""
                SELECT object_id,business_version FROM fams_attachment
                WHERE business_type=? AND business_id=? AND deleted_at IS NULL FOR UPDATE
                """, (rs, rowNum) -> new DiscardCandidate(rs.getString("object_id"), rs.getLong("business_version")),
                type, scope);
        var now = clock.instant();
        String run = UUID.randomUUID().toString();
        for (var row : rows) {
            String object = row.objectId();
            long version = row.businessVersion();
            db.update(
                    "UPDATE fams_attachment SET deleted_at=?,business_version=business_version+1"
                            + " WHERE object_id=?",
                    now,
                    object);
            db.update(
                    "INSERT INTO"
                        + " fams_attachment_deletion_job(object_id,reason,next_attempt_at,created_at)"
                        + " VALUES (?,?,?,?)",
                    object,
                    reason,
                    now,
                    now);
            db.update(
                    "INSERT INTO"
                        + " fams_attachment_cleanup_audit(object_id,run_id,action,executor_kind,before_business_version,after_business_version,expiry_cutoff,occurred_at)"
                        + " VALUES (?,?,?,'DOMAIN_RETENTION',?,?,?,?)",
                    object,
                    run,
                    reason,
                    version,
                    version + 1,
                    now,
                    now);
        }
    }
}
