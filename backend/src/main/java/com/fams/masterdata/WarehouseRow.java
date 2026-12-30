package com.fams.masterdata;

import java.time.Instant;

record WarehouseRow(
        long id,
        String code,
        String name,
        String description,
        String status,
        long version) {
}

final class NewWarehouseRow extends NewCatalogRow {
    NewWarehouseRow(String code, String normalizedCode, String name, String description, long actorId, Instant now) {
        super(code, normalizedCode, name, description, actorId, now);
    }
}
