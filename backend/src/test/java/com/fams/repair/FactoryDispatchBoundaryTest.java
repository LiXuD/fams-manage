package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class FactoryDispatchBoundaryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RepairFactoryScopeRepository scopes = mock(RepairFactoryScopeRepository.class);
    private final RepairFactoryRoundRepository.Round round = mock(RepairFactoryRoundRepository.Round.class);
    private final RepairFactoryCosts costs = new RepairFactoryCosts(db, scopes);

    @Test
    void missingAuthorizationAndUnassessedReturnsBothBlockDispatch() {
        reject("REPAIR_FACTORY_COST_SCOPE_REQUIRED");
        verifyNoInteractions(db);
        authorize("UNLIMITED", null);
        when(db.queryForList(contains("actual_cost IS NULL"), eq(Long.class), eq(1L))).thenReturn(List.of(5L));
        reject("REPAIR_FACTORY_COST_SCOPE_REQUIRED");
        verifyNoInteractions(round);
    }

    @Test
    void latestQuoteReplacesCurrentRoundCostInsteadOfCountingItTwice() {
        var scope = authorize("LIMITED", new BigDecimal("100.00"));
        when(round.id()).thenReturn(4L);
        when(round.actualCost()).thenReturn(new BigDecimal("20.00"));
        when(db.queryForList(contains("SELECT actual_cost"), eq(BigDecimal.class), eq(1L)))
                .thenReturn(List.of(new BigDecimal("60.00"), new BigDecimal("20.00")));
        reject("REPAIR_FACTORY_QUOTE_REQUIRED");
        when(db.queryForList(contains("SELECT amount"), eq(BigDecimal.class), eq(4L)))
                .thenReturn(List.of(new BigDecimal("40.00"))).thenReturn(List.of(new BigDecimal("40.01")));
        assertThat(costs.dispatchScope(1, round)).isSameAs(scope);
        reject("REPAIR_FACTORY_COST_SCOPE_REQUIRED");
    }

    @Test
    void unlimitedScopeDoesNotPublishAFictitiousZeroCeiling() {
        var scope = authorize("UNLIMITED", null);
        assertThat(costs.dispatchScope(1, round)).isSameAs(scope);
        var summary = costs.summary(1);
        assertThat(summary.costLimit()).isNull();
        assertThat(summary.costPolicy()).isEqualTo("UNLIMITED");
        assertThat(summary.overrun()).isFalse();
        assertThat(summary.followupOpen()).isFalse();
    }

    @Test
    void missingAmountIsNotZero() {
        assertThatThrownBy(() -> RepairFactoryCostPolicy.amount(null))
                .isInstanceOf(RepairFailure.class).hasMessage("REPAIR_FACTORY_COST_AMOUNT_INVALID");
    }

    private RepairFactoryScopeRepository.Scope authorize(String mode, BigDecimal limit) {
        var scope = mock(RepairFactoryScopeRepository.Scope.class);
        when(scope.costPolicy()).thenReturn(mode);
        when(scope.costLimit()).thenReturn(limit);
        when(scopes.lockLatest(1, "APPROVED")).thenReturn(scope);
        return scope;
    }

    private void reject(String code) {
        assertThatThrownBy(() -> costs.dispatchScope(1, round)).isInstanceOf(RepairFailure.class).hasMessage(code);
    }
}
