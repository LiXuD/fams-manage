package com.fams.loss;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext.Current;
import com.fams.auth.Role;
import com.fams.loss.LossReadRepository.Report;

import java.util.Set;

import org.junit.jupiter.api.Test;

class LossReportPolicyTest {
    private final Current operator = new Current(1L, "operator", 2L, 3L, Set.of(Role.WAREHOUSE_OPERATOR));
    private final Report row = mock(Report.class);

    @Test
    void everyLinkedProcessorMustMatchBeforeClaim() {
        when(row.reportStatus()).thenReturn("WAITING_WAREHOUSE_CLAIM");
        assertTrue(new LossReportPolicy(1L, 1L, null).actions(operator, row, null, null, false, true).claim());
        assertFalse(new LossReportPolicy(1L, 2L, null).actions(operator, row, null, null, false, true).claim());
        assertFalse(new LossReportPolicy(1L, 1L, 2L).actions(operator, row, null, null, false, true).claim());
    }

    @Test
    void activeFactoryProcessorCannotBypassTheLinkedRecovery() {
        when(row.reportStatus()).thenReturn("SEARCHING");
        when(row.processorAccountId()).thenReturn(1L);
        var actions = new LossReportPolicy(1L, null, null).actions(operator, row, null, null, false, true);
        assertTrue(actions.recoverFactory());
        assertFalse(actions.recoverOriginal());
        assertFalse(actions.requestRecovery());
    }
}
