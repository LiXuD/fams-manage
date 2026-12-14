package com.fams.asset;

import com.fams.masterdata.AssetMasterDataPort;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Creates pending inbound cards from confirmed daily import rows. */
@Component
@Profile("fams-product")
public class AssetDailyPublicationPort {
    /** Resolved daily row including the planned inbound destination. */
    public record Row(String code, String name, long categoryId, long organizationId, String model,
                      String unit, String serial, long warehouseId, Long locationId) { }

    /** Batch identity and the business clock used for new cards. */
    public record Context(UUID batchId, int sheetRow, long actorId, String username,
                          long parameterId, LocalDate businessDate, Instant now) { }

    /** Identity written to the import result. */
    public record Created(long id, String code) { }

    private final AssetRepository assets;
    private final AssetMapper mapper;
    private final AssetMasterDataPort masterData;
    private final AssetSecretCodec codec;
    private final ObjectMapper json;

    AssetDailyPublicationPort(AssetRepository assets, AssetMapper mapper, AssetMasterDataPort masterData,
                              AssetSecretCodec codec, ObjectMapper json) {
        this.assets = assets;
        this.mapper = mapper;
        this.masterData = masterData;
        this.codec = codec;
        this.json = json;
    }

    /**
     * Inserts a draft, its QR token and its origin event in the publication transaction.
     *
     * @param row freshly validated row
     * @param context owning batch and actor
     * @return card identity with its final code
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Created create(Row row, Context context) {
        String code = row.code();
        Long reservationId = null;
        if (code.isEmpty()) {
            var allocation = masterData.reserveAssetCodes(row.categoryId(), 1).getFirst();
            code = allocation.code();
            reservationId = allocation.reservationId();
        }
        var card = new AssetWrite.Card();
        card.name = row.name();
        card.categoryId = row.categoryId();
        card.organizationId = row.organizationId();
        card.warehouseId = row.warehouseId();
        card.locationId = row.locationId();
        card.model = row.model();
        card.unit = row.unit();
        card.serial = row.serial().isBlank() ? null : row.serial();
        card.serialNormalized = card.serial == null ? null : card.serial.toUpperCase(Locale.ROOT);
        card.source = "DAILY_IMPORT";
        long id = assets.insert(code, new AssetWrite.Draft(card, context.businessDate(),
                context.parameterId(), context.actorId(), context.username(), null, context.now()));
        if (reservationId != null) {
            masterData.markUsed(reservationId);
        }
        String token = codec.token();
        assets.insertTag(id, codec.encrypt(token), codec.hash(token), context.now());
        assets.event(id, "ASSET_DAILY_IMPORTED", context.now(), json.writeValueAsString(Map.of(
                "batchId", context.batchId().toString(), "sheetRow", context.sheetRow(),
                "source", "DAILY_IMPORT")), context.actorId());
        return new Created(id, code);
    }

    /**
     * Cancels a daily draft held under the batch rollback lock and archives its QR token.
     *
     * @param assetId id of the locked draft
     * @param batchId original import batch
     * @param actorId executing warehouse operator
     * @param reason approved rollback reason
     * @param now effective cancellation time
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void cancel(long assetId, UUID batchId, long actorId, String reason, Instant now) {
        var tag = assets.tag(assetId);
        if (tag == null || assets.cancel(assetId, 0, reason, actorId, now) != 1) {
            throw new IllegalStateException("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
        }
        assets.archiveTag(assetId, tag.tokenHash(), tag.issuedAt().toInstant(ZoneOffset.UTC), now,
                "DAILY_IMPORT_ROLLBACK");
        mapper.deleteTag(assetId);
        assets.event(assetId, "ASSET_DAILY_IMPORT_ROLLED_BACK", now,
                json.writeValueAsString(Map.of("batchId", batchId.toString(), "reason", reason)), actorId);
    }
}
