package com.fams.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class AssetIdsTest {
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"0", "-1", " 1", "a", "9223372036854775808"})
    void invalidReferencesDoNotDiscloseResourceDetails(String value) {
        var failure = assertThrows(AssetOperationException.class, () -> AssetIds.parseId(value));
        assertEquals(404, failure.status());
        assertEquals("ASSET_NOT_FOUND", failure.code());
    }

    @Test
    void acceptsHistoricalPositiveDecimalForms() {
        assertEquals(1L, AssetIds.parseId("+001"));
        assertEquals(Long.MAX_VALUE, AssetIds.parseId(Long.toString(Long.MAX_VALUE)));
    }
}
