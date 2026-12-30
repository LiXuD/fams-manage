package com.fams.masterdata;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.LongFunction;

/** Catalog codes are normalized for lookup. Descriptions retain their original whitespace. */
final class CatalogRules {
    private CatalogRules() { }

    static String normalizeCode(String value) {
        return Normalizer.normalize(value.strip(), Normalizer.Form.NFKC).toUpperCase(Locale.ROOT);
    }

    static String required(String value, int maximumLength, String field) {
        if (value == null || value.isBlank() || value.strip().length() > maximumLength) {
            throw MasterDataOperationException.invalid(field + " must be non-empty and within its limit.");
        }
        return value.strip();
    }

    static String optional(String value, int maximumLength) {
        if (value != null && value.length() > maximumLength) {
            throw MasterDataOperationException.invalid("Description exceeds its limit.");
        }
        return value;
    }

    /** Guard both a newly introduced cycle and a pre-existing loop above the proposed parent. */
    static void walkAncestors(Long parentId, Long childId, LongFunction<Long> parentOf,
            String cycleCode, String message) {
        Set<Long> visited = new HashSet<>();
        if (childId != null) {
            visited.add(childId);
        }
        Long current = parentId;
        while (current != null) {
            if (!visited.add(current)) {
                throw new MasterDataOperationException(cycleCode, message, 409);
            }
            current = parentOf.apply(current);
        }
    }

    static void requireOne(int count) {
        if (count != 1) {
            throw MasterDataOperationException.writeConflict("The catalog write was not applied.");
        }
    }
}
