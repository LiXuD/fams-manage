package com.fams.scrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetScrapPort;
import com.fams.business.InitialScrapPort;
import com.fams.loan.LoanRepairPort;
import com.fams.loss.LossInitialPort;
import com.fams.repair.RepairScrapPort;
import com.fams.repair.RepairService;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ScrapOpeningGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ScrapInitialRepository repository = mock(ScrapInitialRepository.class);
    private final LossInitialPort losses = mock(LossInitialPort.class);
    private final LoanRepairPort loans = mock(LoanRepairPort.class);
    private final ScrapInitialPort service = new ScrapInitialPort(db, repository, new ObjectMapper(),
            mock(AssetScrapPort.class), loans, losses, null);

    @ParameterizedTest
    @CsvSource({"BORROWED,2,PENDING_SCRAP,ACTIVE,NORMAL,0,false", "IN_USE,1,PENDING_SCRAP,ACTIVE,NORMAL,0,false",
            "IN_USE,2,IN_USE,ACTIVE,NORMAL,0,false", "IN_USE,2,PENDING_SCRAP,DRAFT,NORMAL,0,false",
            "IN_USE,2,PENDING_SCRAP,ACTIVE,LOST,0,false", "IN_USE,2,PENDING_SCRAP,ACTIVE,NORMAL,1,false",
            "IN_USE,2,PENDING_SCRAP,ACTIVE,NORMAL,0,true"})
    void standaloneRequiresOriginalCardWithoutOtherBusiness(String before, int row, String lifecycle,
            String stage, String exception, long version, boolean busy) {
        var source = new AssetScrapPort.SourceRow(1, "A", "设备", "S", lifecycle, exception, stage,
                "PERSONAL", null, 3L, 4L, 5L, null, version);
        when(repository.lockStandaloneAsset(1)).thenReturn(source);
        when(repository.lockHasOpenAssetBusiness(1)).thenReturn(busy);
        assertThatThrownBy(() -> service.open(opening(before, row)))
                .isInstanceOf(IllegalStateException.class).hasMessage("ASSET_IMPORT_SCRAP_FACT_INVALID");
        verify(repository, never()).insertOpening(any());
    }

    @Test
    void lossRequiresConsistentLoanAndBothSuccessfulCardTransitions() {
        var facts = new InitialScrapPort.LossFacts(Instant.EPOCH, "地点", Instant.EPOCH, "依据");
        when(losses.open(any(), any(), any(), any(), any(), any()))
                .thenReturn(new LossInitialPort.Confirmed(2, "{}", "{}"));
        rejectLoss(facts, "IN_USE");
        when(db.update(contains("SET exception_status='LOST'"), any(Object[].class))).thenReturn(1);
        rejectLoss(facts, "BORROWED");
        when(loans.open(1)).thenReturn(new LoanRepairPort.Context(3, 1, 4, 5, LocalDate.EPOCH));
        rejectLoss(facts, "IN_USE");
        verify(repository, never()).insertOpening(any());
        rejectLoss(facts, "BORROWED");
        verify(repository).insertOpening(any());
        verify(db, never()).update(contains("INSERT INTO fams_asset_business_lock"), any(Object[].class));
    }

    private void rejectLoss(InitialScrapPort.LossFacts facts, String lifecycle) {
        assertThatThrownBy(() -> service.openLoss(opening(lifecycle, 2), facts, LocalDate.EPOCH, "UTC"))
                .isInstanceOf(IllegalStateException.class).hasMessage("ASSET_IMPORT_INITIAL_LOSS_INVALID");
    }

    private InitialScrapPort.Opening opening(String lifecycle, int row) {
        return new InitialScrapPort.Opening(1, lifecycle, "原因", "现状", "遗失核销",
                2, UUID.randomUUID(), row, Instant.EPOCH);
    }

    @ParameterizedTest
    @CsvSource({"OTHER,PENDING_ADMIN_DECISION,0", "LOSS,APPROVED,0", "REPAIR,PENDING_ADMIN_DECISION,1"})
    void changedOpeningBlocksRollback(String source, String status, long version) {
        UUID batch = UUID.randomUUID();
        var row = new ScrapInitialRepository.RollbackRequest(1, source, 2L, 3, status, version);
        when(repository.lockRollbackRequests(4, batch)).thenReturn(List.of(row));
        assertThatThrownBy(() -> service.assertReversible(4, batch))
                .isInstanceOf(IllegalStateException.class).hasMessage("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
        org.mockito.Mockito.verifyNoInteractions(db);
    }

    @Test
    void ambiguousOpeningCannotCancelEitherRequest() {
        UUID batch = UUID.randomUUID();
        var one = new ScrapInitialRepository.RollbackRequest(1, "STANDALONE", null, 3, "PENDING_ADMIN_DECISION", 0);
        var two = new ScrapInitialRepository.RollbackRequest(2, "STANDALONE", null, 3, "PENDING_ADMIN_DECISION", 0);
        when(repository.lockRollbackRequests(4, batch)).thenReturn(List.of(one, two));
        assertThatThrownBy(() -> service.cancel(4, batch, Instant.EPOCH))
                .isInstanceOf(IllegalStateException.class).hasMessage("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
        org.mockito.Mockito.verifyNoInteractions(db);
    }

    @Test
    void factoryLossRequiresOwnerAndSuccessfulReleaseOfOriginalLock() {
        var repairs = mock(RepairScrapPort.class);
        var port = new ScrapInitialPort(db, repository, new ObjectMapper(), mock(AssetScrapPort.class), loans, losses, repairs);
        var input = opening("FACTORY_REPAIR", 2);
        var facts = new InitialScrapPort.LossFacts(Instant.EPOCH, "地点", Instant.EPOCH, "依据");
        when(repository.lockFactoryLoss(input, Instant.EPOCH)).thenReturn(new ScrapInitialRepository.FactoryRound(3, 4));
        var source = mock(RepairService.FactoryLossScrap.class);
        when(repairs.factoryLossScrap(3, 4, 1, 2)).thenReturn(null, source);
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(port, "initialFactoryLoss", input, facts))
                    .hasMessage("ASSET_IMPORT_INITIAL_LOSS_INVALID");
        }
        when(db.update(contains("INITIAL_FACTORY_LOSS"), any(Object[].class))).thenReturn(1);
        Object result = ReflectionTestUtils.invokeMethod(port, "initialFactoryLoss", input, facts);
        assertThat(result).isSameAs(source);
        verify(db).update(contains("UPDATE fams_todo"), any(Object[].class));
    }

    @Test
    void nonBorrowedLossWithoutLoanReachesGuardedCardTransition() {
        var facts = new InitialScrapPort.LossFacts(Instant.EPOCH, "地点", Instant.EPOCH, "依据");
        when(losses.open(any(), any(), any(), any(), any(), any()))
                .thenReturn(new LossInitialPort.Confirmed(2, "{}", "{}"));
        when(db.update(contains("SET exception_status='LOST'"), any(Object[].class))).thenReturn(1);
        rejectLoss(facts, "IN_USE");
        verify(repository).insertOpening(any());
    }

    @Test
    void failedRollbackLockPreventsClosingApprovalTodo() {
        UUID batch = UUID.randomUUID();
        var request = new ScrapInitialRepository.RollbackRequest(1, "STANDALONE", null, 3, "PENDING_ADMIN_DECISION", 0);
        when(repository.lockRollbackRequests(4, batch)).thenReturn(List.of(request));
        assertThatThrownBy(() -> service.cancel(4, batch, Instant.EPOCH)).hasMessage("ASSET_IMPORT_ROLLBACK_DOWNSTREAM");
        verify(db, never()).update(contains("UPDATE fams_todo"), any(Object[].class));
    }
}
