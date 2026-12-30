package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

class FactoryCostLimitTest {
    @ParameterizedTest
    @CsvSource({"LIMITED,0.01,0.01", "LIMITED,999999999999.99,999999999999.99",
            "NO_COST,'',0", "UNLIMITED,'',", "'','',"})
    void validAmountOrMissingPolicyDoesNotAddSecondaryError(String policy, String raw, BigDecimal expected) {
        var errors = new ArrayList<AssetImportWorkbook.CellError>();
        assertThat(limit(policy, raw, errors)).isEqualTo(expected);
        assertThat(errors).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"LIMITED,0", "LIMITED,-1", "LIMITED,0.001", "LIMITED,1000000000000",
            "LIMITED,''", "NO_COST,1", "UNLIMITED,1", "OTHER,''"})
    void rejectInconsistentAmountOrUnknownPolicy(String policy, String raw) {
        var errors = new ArrayList<AssetImportWorkbook.CellError>();
        limit(policy, raw, errors);
        assertThat(errors).extracting(AssetImportWorkbook.CellError::reason)
                .containsExactly("INVALID_INITIAL_FACTORY_COST_POLICY");
    }

    private BigDecimal limit(String policy, String raw, ArrayList<AssetImportWorkbook.CellError> errors) {
        var row = new AssetImportWorkbook.DataRow(2, Map.of("金额", raw));
        return ReflectionTestUtils.invokeMethod(AssetImportPreflight.class, "factoryCostLimit",
                row, Map.of("factoryCostLimit", "金额"), policy, errors);
    }
}
