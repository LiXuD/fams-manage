package com.fams.asset;

import java.util.Locale;

enum AssetReferenceKind {
    CATEGORY,
    ORGANIZATION,
    WAREHOUSE,
    LOCATION,
    BRAND,
    MANUFACTURER,
    EMPLOYEE;

    String key() {
        return name().toLowerCase(Locale.ROOT);
    }
}
