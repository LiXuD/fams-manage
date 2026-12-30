package com.fams.transfer;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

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

class TransferReassignmentContractTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final TransferReadRepository reads = mock(TransferReadRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final TransferReadRepository.Summary request = mock(TransferReadRepository.Summary.class);
    private final TransferService service = new TransferService(db, reads, new ObjectMapper(), Clock.systemUTC(),
            actors, null, null);
    private final TransferController.ReassignmentItem first = new TransferController.ReassignmentItem(4, 1, "READY", 2);

    @BeforeEach
    void processing() {
        var current = mock(RequisitionActorContext.Current.class);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(reads.lockedAccount(2)).thenReturn(new TransferReadRepository.Account("ENABLED", false, 3L));
        when(reads.hasLockedWarehouseRole(2, 3L)).thenReturn(true);
        when(reads.lockedRequest(1)).thenReturn(request);
        when(request.approvedVersion()).thenReturn(1L);
        when(request.processorAccountId()).thenReturn(9L);
        when(request.requestStatus()).thenReturn("PROCESSING");
    }

    @Test
    void absentDisabledAndUninitializedAccountsCannotReceiveTransfers() {
        String code = "TRANSFER_PROCESSOR_INVALID";
        when(reads.lockedAccount(2)).thenReturn(null, new TransferReadRepository.Account("DISABLED", false, 3L),
                new TransferReadRepository.Account("ENABLED", true, 3L));
        for (int i = 0; i < 3; i++) {
            reject(code, List.of(first));
        }
    }

    @Test
    void requireApprovalOwnershipAndActiveItems() {
        when(request.approvedVersion()).thenReturn(null);
        reject("TRANSFER_NOT_APPROVED", List.of(first));
        when(request.approvedVersion()).thenReturn(1L);
        when(request.ownershipVersion()).thenReturn(3L);
        reject("TRANSFER_OWNERSHIP_CHANGED", List.of(first));
        when(request.ownershipVersion()).thenReturn(0L);
        var item = item(4);
        when(item.itemStatus()).thenReturn("CANCELLED");
        when(reads.lockedItems(1)).thenReturn(List.of(item));
        reject("TRANSFER_STATE_CHANGED", List.of(first));
        when(item.itemStatus()).thenReturn("READY");
        when(reads.lockedAssetVersions(item)).thenReturn(List.of());
        reject("TRANSFER_LOCK_CHANGED", List.of(first));
    }

    @ParameterizedTest
    @CsvSource({"4,1,READY,2", "6,1,READY,2", "5,3,READY,2", "5,1,CANCELLED,2", "5,1,READY,7"})
    void wholeSnapshotMustMatchByIdVersionStatusAndLock(long id, long version, String status, long lock) {
        var rows = List.of(item(4), item(5));
        when(reads.lockedItems(1)).thenReturn(rows);
        String code = "TRANSFER_REASSIGNMENT_SNAPSHOT_CHANGED";
        reject(code, List.of(first));
        reject(code, List.of(first, new TransferController.ReassignmentItem(id, version, status, lock)));
    }

    private TransferReadRepository.Item item(long id) {
        var row = mock(TransferReadRepository.Item.class);
        when(row.id()).thenReturn(id);
        when(row.version()).thenReturn(1L);
        when(row.itemStatus()).thenReturn("READY");
        when(reads.lockedAssetVersions(row)).thenReturn(List.of(2L));
        return row;
    }

    private void reject(String code, List<TransferController.ReassignmentItem> items) {
        var change = new TransferController.Reassignment(2, 0, "交接", "已核对", true, items);
        assertThatThrownBy(() -> service.reassign(actor, 1, 0, "key", change))
                .isInstanceOf(TransferFailure.class).hasMessage(code);
        verifyNoInteractions(db);
    }
}
