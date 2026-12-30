package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentEvidencePort;
import com.fams.auth.RepairCostAccess;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class RepairDecisionBranchTest {
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RepairFactoryHeaderRepository headers = mock(RepairFactoryHeaderRepository.class);
    private final RepairCostAccess costs = mock(RepairCostAccess.class);

    @ParameterizedTest
    @CsvSource({",1,false", "1,,false", "1,2,true"})
    void adminCanReassignOnlyWithLockAndProcessor(Long lock, Long processor, boolean expected) {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        var header = mock(RepairReadRows.Header.class);
        when(header.repairStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(header.processorAccountId()).thenReturn(processor);
        var policy = new RepairDetailPolicy(current, header, lock, null);
        var actions = policy.actions(new RepairDetailPolicy.Handling(false, false, false),
                new RepairDetailPolicy.ReturnAccess(false, false), false, null);
        assertThat(actions.reassign()).isEqualTo(expected);
    }

    @Test
    void absentEvidenceProviderDisablesPhotosAndCostRemainsPrivate() {
        var actor = mock(RequisitionActorContext.Actor.class);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        var header = mock(RepairFactoryHeaderRepository.Header.class);
        when(header.id()).thenReturn(3L);
        when(headers.lock(3)).thenReturn(header);
        var view = factory().get(actor, 3);
        assertThat(view.repairId()).isEqualTo("3");
        assertThat(view.photosAvailable()).isFalse();
        assertThat(view.costSummary()).isNull();
    }

    @ParameterizedTest
    @CsvSource({"OTHER,,true,REPAIR_FACTORY_ORIGINAL_RECEIPT_REQUIRED",
            "RESTORED,1.00,true,REPAIR_FACTORY_COST_PERMISSION_REQUIRED",
            "STILL_FAULTY,,false,REPAIR_FACTORY_COST_PERMISSION_REQUIRED"})
    void originalReceiptRejectsUnknownConditionAndUnauthorizedAssessment(
            String condition, String amount, boolean unassessed, String code) {
        var input = mock(RepairFactoryInput.OriginalReceipt.class);
        when(input.originalPhysicalIdentityChecked()).thenReturn(true);
        when(input.conditionResult()).thenReturn(condition);
        when(input.actualCost()).thenReturn(amount);
        when(input.costUnassessed()).thenReturn(unassessed);
        var round = mock(RepairFactoryRoundRepository.Round.class);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(factory(), "verifyReceiptCost", input, round, current))
                .isInstanceOf(RepairFailure.class).hasMessage(code);
    }

    private RepairFactoryService factory() {
        var evidence = new StaticListableBeanFactory().getBeanProvider(AttachmentEvidencePort.class);
        return new RepairFactoryService(costs, mock(JdbcTemplate.class), null, null, null, headers,
                mock(RepairFactoryScopeRepository.class), null, null, new ObjectMapper(), Clock.systemUTC(),
                actors, null, mock(RepairFactoryGuard.class), evidence, null, null, null);
    }
}
