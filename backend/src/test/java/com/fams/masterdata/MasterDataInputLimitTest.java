package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class MasterDataInputLimitTest {
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", " aaa "})
    void requiredFieldValidatesTrimmedLength(String value) {
        assertThatThrownBy(() -> CatalogRules.required(value, 2, "code"))
                .isInstanceOf(MasterDataOperationException.class);
    }

    @Test
    void requiredCodeIsTrimmedButDescriptionKeepsWhitespace() {
        assertThat(CatalogRules.required(" ab ", 2, "code")).isEqualTo("ab");
        assertThat(CatalogRules.optional(" a ", 3)).isEqualTo(" a ");
        assertThatThrownBy(() -> CatalogRules.optional(" a ", 2)).isInstanceOf(MasterDataOperationException.class);
    }

    @Test
    void missingOrShortPhoneKeyFailsAtConfigurationTime() {
        String fixture = "x".repeat(32);
        assertThatThrownBy(() -> new MasterDataPhoneCodec(null, fixture)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MasterDataPhoneCodec("x".repeat(31), fixture))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void absentPhoneHasNeitherStoredContentNorLookupIndex() {
        var codec = new MasterDataPhoneCodec("p".repeat(32), "l".repeat(32));
        assertThat(codec.encrypt("  ")).isNull();
        assertThat(codec.lookupHash("  ")).isNull();
        assertThat(codec.encrypt(null)).isNull();
        assertThat(codec.lookupHash(null)).isNull();
    }
}
