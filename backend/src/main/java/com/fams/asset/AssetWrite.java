package com.fams.asset;

import java.time.Instant;
import java.time.LocalDate;

/** Named inputs for creating, correcting and publishing an asset card. */
final class AssetWrite {
    private AssetWrite() {}

    static final class Card {
        String name;
        Long categoryId;
        Long organizationId;
        Long warehouseId;
        Long locationId;
        Long brandId;
        Long manufacturerId;
        String model;
        String unit;
        String serial;
        String serialNormalized;
        LocalDate acquisitionDate;
        LocalDate warrantyDate;
        String provider;
        String contact;
        byte[] phoneCiphertext;
        String source;
        String notes;
        String extensionJson;
    }

    record Draft(Card card, LocalDate businessDate, long parameterId, long actorId, String username,
                 Long sourceAssetId, Instant now) {}

    record Correction(long id, long version, Card card, long actorId, Instant now) {}

    record Initial(String code, String name, long categoryId, String model, String unit, long organizationId,
                   String serial, String serialNormalized, String lifecycle, String custody, Long warehouseId,
                   Long locationId, Long usingOrganizationId, Long employeeId, Long departmentEmployeeId,
                   LocalDate businessDate, long parameterId, long actorId, String username, Instant now) {}

    static final class GeneratedKey {
        private long id;

        public void setId(long id) {
            this.id = id;
        }

        long requiredId(int affectedRows) {
            if (affectedRows != 1 || id <= 0) {
                throw new IllegalStateException("An asset insert must return exactly one generated id.");
            }
            return id;
        }
    }
}
