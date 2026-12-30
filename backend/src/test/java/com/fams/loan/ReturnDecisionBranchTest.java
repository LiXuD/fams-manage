package com.fams.loan;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetHandoverPort;
import com.fams.asset.AssetReturnPort;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class ReturnDecisionBranchTest {
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final AssetReturnRepository repository = mock(AssetReturnRepository.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetReturnReassignmentService service = new AssetReturnReassignmentService(
            db, repository, actors, null, new ObjectMapper(), Clock.systemUTC());

    @BeforeEach
    void authenticated() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
    }

    @ParameterizedTest
    @CsvSource({"MISSING,false", "DISABLED,false", "ENABLED,true"})
    void ineligibleProcessorCannotTakeOwnership(String status, boolean mustReset) {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        if (!"MISSING".equals(status)) {
            when(repository.lockProcessor(5L)).thenReturn(
                    new AssetReturnRepository.ProcessorAccount(7L, status, mustReset));
        }
        reject("RETURN_PROCESSOR_INVALID");
    }

    @ParameterizedTest
    @CsvSource({"6,2", "5,1"})
    void staleOwnerOrSameProcessorCannotReassign(long processor, long ownership) {
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(repository.lockProcessor(5L)).thenReturn(
                new AssetReturnRepository.ProcessorAccount(7L, "ENABLED", false));
        when(repository.lockEligibleProcessor(5L, 7L)).thenReturn(true);
        processing(processor, ownership);
        reject("RETURN_OWNERSHIP_CHANGED");
    }

    private void reject(String code) {
        var input = new AssetReturnReassignmentController.Reassignment(5, 1, "交接", "已复核", true, List.of());
        assertThatThrownBy(() -> service.reassign(actor, 1, 3, "key", input))
                .isInstanceOf(LoanFailure.class).hasMessage(code);
        verifyNoInteractions(db);
    }

    private AssetReturnRepository.ReturnRow processing(long processor, long ownership) {
        var row = mock(AssetReturnRepository.ReturnRow.class);
        when(row.returnStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(row.processorAccountId()).thenReturn(processor);
        when(row.ownershipVersion()).thenReturn(ownership);
        when(row.version()).thenReturn(3L);
        when(repository.lockReturn(1)).thenReturn(row);
        return row;
    }

    @Test
    void failedLoanClosureStopsBeforeReleaseAndReturnCompletion() {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(current.id()).thenReturn(5L);
        var row = processing(5, 1);
        when(row.assetId()).thenReturn(9L);
        when(row.loanId()).thenReturn(8L);
        when(repository.lockAsset(9)).thenReturn(new AssetReturnRepository.AssetState(
                1L, "PERSONAL", 2L, null, "BORROWED", "NORMAL", "ACTIVE", 1L, 0, "A01"));
        when(repository.lockWarehouse(2)).thenReturn(new AssetReturnRepository.WarehouseTarget("ACTIVE", 1));
        when(repository.lockLocation(3)).thenReturn(new AssetReturnRepository.LocationTarget("ACTIVE", 2L, "BIN", 1));
        var input = new AssetReturnController.Inspection("NORMAL", "A01", "完好", 2L, 1L, 3L, 1L, 0, 0, null);
        var returns = new AssetReturnService(db, repository, new ObjectMapper(), Clock.systemUTC(),
                actors, mock(AssetReturnPort.class), mock(AssetHandoverPort.class), null, null);
        assertThatThrownBy(() -> returns.inspect(actor, 1, 3, "key", input))
                .isInstanceOf(LoanFailure.class).hasMessage("RETURN_LOAN_CHANGED");
        verify(db).update(startsWith("UPDATE fams_loan SET"), any(), any(), eq(8L));
        verify(db).update(startsWith("DELETE FROM fams_idempotency_record"), eq(5L), eq("return:inspect"),
                eq("key"), any());
        verifyNoMoreInteractions(db);
    }
}
