package com.fams.inventory;

import com.fams.persistence.StoredFingerprint;

/** The caller supplies the original canonical text, including its version and field separators. */
final class InventoryFingerprint {
    private InventoryFingerprint() { }

    static String hash(String value) {
        return StoredFingerprint.hash(value);
    }
}
