package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.product.contract.model.NumberingDatePart;
import com.fams.product.contract.model.NumberingMode;
import com.fams.product.contract.model.NumberingTarget;
import java.time.Clock;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class NumberingConfigBoundaryTest {
    private final NumberingRuleRepository rules = mock(NumberingRuleRepository.class);
    private final NumberingRuleService service =
            new NumberingRuleService(rules, null, null, new ObjectMapper(), Clock.systemUTC());

    @Test
    void enterpriseRequiresCompleteConfigurationAndBoundedSequence() {
        var asset = NumberingTarget.ASSET;
        var enterprise = NumberingMode.ENTERPRISE;
        var none = NumberingDatePart.NONE;
        invalid(null, enterprise, "A", none, 1);
        invalid(asset, null, "A", none, 1);
        invalid(asset, enterprise, "A", null, 1);
        invalid(asset, enterprise, "A", none, null);
        invalid(asset, enterprise, "A", none, 0);
        invalid(asset, enterprise, "A", none, 17);
        invalid(asset, enterprise, "A".repeat(33), none, 1);
        assertThatCode(() -> validate(asset, enterprise, "A".repeat(32), none, 16)).doesNotThrowAnyException();
        assertThatCode(() -> validate(asset, enterprise, "", none, 1)).doesNotThrowAnyException();
    }

    @Test
    void categoryPrefixesAreMandatoryAndCaseInsensitive() {
        for (List<String> values : List.of(List.<String>of(), Collections.<String>singletonList(null),
                List.of("A B"))) {
            when(rules.activeCategoryPrefixes()).thenReturn(values);
            assertThat(assertThrows(MasterDataOperationException.class, this::category).code())
                    .isEqualTo("NUMBERING_CATEGORY_PREFIX_MISSING");
        }
        when(rules.activeCategoryPrefixes()).thenReturn(List.of("FA", "fa"));
        assertThat(assertThrows(MasterDataOperationException.class, this::category).code())
                .isEqualTo("NUMBERING_CATEGORY_PREFIX_CONFLICT");
    }

    private void category() {
        validate(NumberingTarget.ASSET, NumberingMode.CATEGORY_PREFIX, null, NumberingDatePart.NONE, 1);
    }

    private void invalid(NumberingTarget target, NumberingMode mode, String prefix, NumberingDatePart date, Integer size) {
        var error = assertThrows(MasterDataOperationException.class, () -> validate(target, mode, prefix, date, size));
        assertThat(error.code()).isEqualTo("MASTER_DATA_INVALID");
    }

    private void validate(NumberingTarget target, NumberingMode mode, String prefix, NumberingDatePart date, Integer size) {
        ReflectionTestUtils.invokeMethod(service, "validated", target, mode, prefix, date, size);
    }
}
