package com.fams.attachment;

import java.io.IOException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fams.auth.AttachmentReaderContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("fams-product")
@ConditionalOnProperty(name = "fams.attachments.quarantine-root")
public class AttachmentReadService {
    public record Content(String filename, String mime, byte[] bytes) {
        public Content { bytes = bytes.clone(); }
        @Override public byte[] bytes() { return bytes.clone(); }
    }
    public record ListedAttachment(String objectId, String filename, String contentType, long sizeBytes,
            String scanStatus, long businessVersion, Object createdAt, long revisionNumber,
            String previousObjectId, String correctionReason, String nextObjectId) {}

    public record DownloadGrant(String url, long expiresAtEpochSecond) {}

    private record Scope(String businessType, long businessId) {}

    private record ReadMetadata(String filename, String contentType, long sizeBytes, String sha256, String scanStatus) {}

    private final JdbcTemplate db;
    private final AttachmentReaderContext actors;
    private final Map<String,AttachmentBusinessPort> businesses;
    private final AttachmentStorage storage;
    private final AttachmentGrantSigner grants;
    public AttachmentReadService(JdbcTemplate db, AttachmentReaderContext actors, AttachmentBusinessPort business,
            AttachmentStorage storage, Clock clock, String secret) {
        this(db, actors, List.of(business), storage, clock, secret);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public AttachmentReadService(JdbcTemplate db, AttachmentReaderContext actors, List<AttachmentBusinessPort> businesses,
            AttachmentStorage storage, Clock clock, @Value("${fams.security.idempotency-hmac-key}") String secret) {
        this.db = db;
        this.actors = actors;
        this.businesses = businesses.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                AttachmentBusinessPort::businessType, value -> value));
        this.storage = storage;
        this.grants = new AttachmentGrantSigner(secret, clock);
    }

    @Transactional
    public List<ListedAttachment> list(long receiptId) { return list("INBOUND", receiptId); }

    @Transactional
    public List<ListedAttachment> list(String businessType, long receiptId) {
        var actor = actors.requireReaderLocked();
        business(businessType).requireReaderLocked(actor.id(), actor.roles(), receiptId);
        return db.query("""
                SELECT a.object_id,a.original_filename,a.content_type,a.size_bytes,a.scan_status,
                       a.business_version,a.created_at,COALESCE(r.revision_number,1) revision_number,
                       r.previous_object_id,r.correction_reason,n.object_id next_object_id
                FROM fams_attachment a
                LEFT JOIN fams_attachment_revision r ON r.object_id=a.object_id
                LEFT JOIN fams_attachment_revision n ON n.previous_object_id=a.object_id
                WHERE a.business_type=? AND a.business_id=? AND a.deleted_at IS NULL
                ORDER BY a.created_at,a.object_id FOR UPDATE
                """, (rs, rowNum) -> new ListedAttachment(rs.getString("object_id"),
                rs.getString("original_filename"), rs.getString("content_type"), rs.getLong("size_bytes"),
                rs.getString("scan_status"), rs.getLong("business_version"),
                JdbcUtils.getResultSetValue(rs, rs.findColumn("created_at")), rs.getLong("revision_number"),
                rs.getString("previous_object_id"), rs.getString("correction_reason"),
                rs.getString("next_object_id")), businessType, receiptId);
    }

    @Transactional
    public DownloadGrant grant(UUID objectId) {
        var actor = actors.requireReaderLocked();
        metadata(actor, objectId);
        var grant = grants.issue(identity(actor, objectId));
        return new DownloadGrant("/api/v1/attachments/" + objectId + "/content?grant=" + grant.token(),
                grant.expiresAtEpochSecond());
    }

    @Transactional(rollbackFor = IOException.class)
    public Content read(UUID objectId, String token) throws IOException {
        var actor = actors.requireReaderLocked();
        grants.verify(token, identity(actor, objectId));
        var row = metadata(actor, objectId);
        try (var stream = storage.open(objectId)) {
            byte[] bytes = stream.readNBytes((int) LocalAttachmentStorage.MAX_FILE_BYTES + 1);
            if (bytes.length != row.sizeBytes()
                    || !hash(bytes).equals(row.sha256())) {
                throw new AttachmentAccessFailure(409, "ATTACHMENT_CONTENT_CHANGED");
            }
            return new Content(row.filename(), row.contentType(), bytes);
        }
    }

    private ReadMetadata metadata(AttachmentReaderContext.Reader actor, UUID objectId) {
        var rows = db.query("SELECT business_type,business_id FROM fams_attachment WHERE object_id=?",
                (rs, rowNum) -> new Scope(rs.getString("business_type"), rs.getLong("business_id")),
                objectId.toString());
        if (rows.isEmpty()) { throw missing(); }
        var scope = rows.getFirst();
        business(scope.businessType()).requireReaderLocked(actor.id(), actor.roles(), scope.businessId());
        var current = db.query("""
                SELECT original_filename,content_type,size_bytes,content_sha256,scan_status
                FROM fams_attachment WHERE object_id=? AND deleted_at IS NULL FOR UPDATE
                """, (rs, rowNum) -> new ReadMetadata(rs.getString("original_filename"), rs.getString("content_type"),
                rs.getLong("size_bytes"), rs.getString("content_sha256"), rs.getString("scan_status")),
                objectId.toString());
        if (current.isEmpty()) { throw missing(); }
        var row = current.getFirst();
        if (!"CLEAN".equals(row.scanStatus())) {
            throw new AttachmentAccessFailure(409, "ATTACHMENT_NOT_CLEAN");
        }
        return row;
    }
    private AttachmentGrantSigner.Identity identity(AttachmentReaderContext.Reader actor, UUID id) {
        return new AttachmentGrantSigner.Identity(id, actor.id(), actor.authEpoch(), actor.authorizationVersion());
    }
    private AttachmentBusinessPort business(String type) {
        var business = businesses.get(type);
        if (business == null) { throw missing(); }
        return business;
    }
    private AttachmentAccessFailure missing() { return new AttachmentAccessFailure(404, "ATTACHMENT_NOT_FOUND"); }
    private String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }
}
