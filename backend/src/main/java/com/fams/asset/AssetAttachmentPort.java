package com.fams.asset;

import com.fams.attachment.AttachmentAccessFailure;
import com.fams.attachment.AttachmentBusinessPort;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** Binds attachment access and registration to the actual asset card and its version. */
@Profile("fams-product")
@Component
class AssetAttachmentPort implements AttachmentBusinessPort {
    static final String SCOPE = "ASSET";

    private final AssetRepository assets;
    private final Clock clock;

    AssetAttachmentPort(AssetRepository assets, Clock clock) {
        this.assets = assets;
        this.clock = clock;
    }

    @Override
    public String businessType() {
        return SCOPE;
    }

    @Override
    public void requireReaderLocked(long actorId, Set<Role> roles, long businessId) {
        if (!roles.contains(Role.ASSET_ADMIN) && !roles.contains(Role.WAREHOUSE_OPERATOR)) {
            throw new AttachmentAccessFailure(403, "ATTACHMENT_FORBIDDEN");
        }
        visible(actorId, assets.lock(businessId));
    }

    @Override
    public void requireUploadAccess(long actorId, long businessId) {
        requireWritable(actorId, businessId, -1, false);
    }

    @Override
    public void requireWritable(long actorId, long businessId, long expectedVersion, boolean lock) {
        AssetLedgerRow row = visible(actorId, lock ? assets.lock(businessId) : assets.find(businessId));
        if (!"DRAFT".equals(row.cardStage()) && !"ACTIVE".equals(row.cardStage())) {
            throw AssetOperationException.conflict("ASSET_ATTACHMENT_READ_ONLY",
                    "Attachments can be added to draft or active asset cards.");
        }
        if (expectedVersion >= 0 && row.version() != expectedVersion) {
            throw versionConflict();
        }
    }

    @Override
    public void registered(long actorId, long businessId, long expectedVersion) {
        if (assets.touch(businessId, expectedVersion, actorId, Instant.now(clock)) != 1) {
            throw versionConflict();
        }
    }

    private AssetLedgerRow visible(long actorId, AssetLedgerRow row) {
        if (row == null || (("DRAFT".equals(row.cardStage()) || "CANCELLED".equals(row.cardStage()))
                && row.creatorAccountId() != actorId)) {
            throw new AttachmentAccessFailure(404, "ATTACHMENT_NOT_FOUND");
        }
        return row;
    }

    private AssetOperationException versionConflict() {
        return AssetOperationException.conflict("ASSET_VERSION_CONFLICT", "The asset version is stale.");
    }
}
