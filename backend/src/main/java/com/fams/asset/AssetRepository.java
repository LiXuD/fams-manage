package com.fams.asset;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** Repository boundary for the AssetMapper aggregate; pass-through persistence calls only. */
@Repository
@Profile("fams-product")
class AssetRepository {

    private final AssetMapper mapper;

    AssetRepository(AssetMapper mapper) {
        this.mapper = mapper;
    }

    long factoryReplacement(long id) {
        return mapper.factoryReplacement(id);
    }

    AssetLedgerRow find(long id) {
        return mapper.find(id);
    }

    AssetLedgerRow lock(long id) {
        return mapper.lock(id);
    }

    List<AssetLedgerRow> list(long actorId, AssetSearchQuery filters, int limit, int offset) {
        return mapper.list(actorId, filters, limit, offset);
    }

    long count(long actorId, AssetSearchQuery filters) {
        return mapper.count(actorId, filters);
    }

    List<String> candidateLoanTimezones(LocalDate earliest, LocalDate latest) {
        return mapper.candidateLoanTimezones(earliest, latest);
    }

    List<AssetReferenceRow> referenceViews(AssetReferenceKind kind, List<Long> ids) {
        return mapper.referenceViews(kind, ids);
    }

    long insert(String code, AssetWrite.Draft draft) {
        var key = new AssetWrite.GeneratedKey();
        return key.requiredId(mapper.insert(code, draft, key));
    }

    long insertInitial(AssetWrite.Initial initial) {
        var key = new AssetWrite.GeneratedKey();
        return key.requiredId(mapper.insertInitial(initial, key));
    }

    int update(AssetWrite.Correction correction) {
        return mapper.update(correction);
    }

    int cancel(long id, long version, String reason, long actorId, Instant now) {
        return mapper.cancel(id, version, reason, actorId, now);
    }

    int activeLock(long assetId) {
        return mapper.activeLock(assetId);
    }

    AssetLockedReference category(long id) {
        return mapper.category(id);
    }

    AssetReferenceRow categoryView(long id) {
        return mapper.categoryView(id);
    }

    String categoryTemplate(long id) {
        return mapper.categoryTemplate(id);
    }

    AssetLockedReference organization(long id) {
        return mapper.organization(id);
    }

    AssetReferenceRow organizationView(long id) {
        return mapper.organizationView(id);
    }

    AssetLockedReference warehouse(long id) {
        return mapper.warehouse(id);
    }

    AssetReferenceRow warehouseView(long id) {
        return mapper.warehouseView(id);
    }

    AssetLockedReference location(long id) {
        return mapper.location(id);
    }

    AssetReferenceRow locationView(long id) {
        return mapper.locationView(id);
    }

    AssetLockedReference brand(long id) {
        return mapper.brand(id);
    }

    AssetReferenceRow brandView(long id) {
        return mapper.brandView(id);
    }

    AssetLockedReference manufacturer(long id) {
        return mapper.manufacturer(id);
    }

    AssetReferenceRow manufacturerView(long id) {
        return mapper.manufacturerView(id);
    }

    AssetReferenceRow employee(long id) {
        return mapper.employee(id);
    }

    AssetTagRow tag(long assetId) {
        return mapper.tag(assetId);
    }

    List<AssetScanAction> scanActions(long assetId, long accountId, long employeeId, boolean assetAdmin) {
        return mapper.scanActions(assetId, accountId, employeeId, assetAdmin);
    }

    Long assetIdByTokenHash(String hash) {
        return mapper.assetIdByTokenHash(hash);
    }

    LocalDateTime tagPlacement(long assetId, long tagVersion, Instant issuedAt) {
        return mapper.tagPlacement(assetId, tagVersion, issuedAt);
    }

    int addTagPlacement(long assetId, long tagVersion, Instant issuedAt, long actorId, Instant confirmedAt) {
        return mapper.addTagPlacement(assetId, tagVersion, issuedAt, actorId, confirmedAt);
    }

    int insertTag(long assetId, byte[] ciphertext, String hash, Instant now) {
        return mapper.insertTag(assetId, ciphertext, hash, now);
    }

    int rotateTag(long assetId, long version, byte[] ciphertext, String hash, Instant now) {
        return mapper.rotateTag(assetId, version, ciphertext, hash, now);
    }

    int archiveTag(long assetId, String hash, Instant validFrom, Instant now, String reason) {
        return mapper.archiveTag(assetId, hash, validFrom, now, reason);
    }

    int touch(long assetId, long version, long actorId, Instant now) {
        return mapper.touch(assetId, version, actorId, now);
    }

    int event(long assetId, String event, Instant now, String summary, long actorId) {
        return mapper.event(assetId, event, now, summary, actorId);
    }

    List<AssetTimelineRow> timeline(long assetId, int limit, int offset) {
        return mapper.timeline(assetId, limit, offset);
    }

    long timelineCount(long assetId) {
        return mapper.timelineCount(assetId);
    }

    AssetReceiptRow replay(long actorId, String operation, String key, Instant now) {
        return mapper.replay(actorId, operation, key, now);
    }

    int record(long actorId, String operation, String key, String digest, int status, String response,
            Long resourceId, Long resourceVersion, Instant now, Instant expiry) {
        return mapper.record(actorId, operation, key, digest, status, response, resourceId,
                resourceVersion, now, expiry);
    }

    long insertPrintJob(AssetTagPrintJobWrite values) {
        var key = new AssetWrite.GeneratedKey();
        return key.requiredId(mapper.insertPrintJob(values, key));
    }

    int insertPrintItem(long jobId, long assetId, long assetVersion, long tagVersion, String assetCode,
            String assetName, byte[] tokenCiphertext) {
        return mapper.insertPrintItem(jobId, assetId, assetVersion, tagVersion, assetCode, assetName,
                tokenCiphertext);
    }

    AssetTagRow.PrintJob printJob(long id, long actorId) {
        return mapper.printJob(id, actorId);
    }

    List<AssetTagRow.PrintItem> printItems(long id) {
        return mapper.printItems(id);
    }

    List<AssetSavedFilterRow> savedFilters(long ownerId, int limit, int offset) {
        return mapper.savedFilters(ownerId, limit, offset);
    }

    long savedFilterCount(long ownerId) {
        return mapper.savedFilterCount(ownerId);
    }

    AssetSavedFilterRow savedFilter(long id, long ownerId) {
        return mapper.savedFilter(id, ownerId);
    }

    long insertSavedFilter(AssetSavedFilterWrite values) {
        var key = new AssetWrite.GeneratedKey();
        return key.requiredId(mapper.insertSavedFilter(values, key));
    }

    int updateSavedFilter(long id, long version, AssetSavedFilterWrite values) {
        return mapper.updateSavedFilter(id, version, values);
    }

    int deleteSavedFilter(long id, long ownerId, long version) {
        return mapper.deleteSavedFilter(id, ownerId, version);
    }

    int audit(long actorId, String event, String requestId, Instant now, String details) {
        return mapper.audit(actorId, event, requestId, now, details);
    }
}
