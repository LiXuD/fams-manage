package com.fams.inbound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

class InboundReassignmentLockTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InboundReassignmentRepository repository = mock(InboundReassignmentRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final InboundReassignmentService service =
            new InboundReassignmentService(db, repository, actors, null, new ObjectMapper(), Clock.systemUTC());

    @BeforeEach
    void admin() {
        var current = mock(RequisitionActorContext.Current.class);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(actors.revalidateLocked(actor)).thenReturn(current);
    }

    @Test
    void snapshotRequiresExactlyOneOwnerOfAProcessingReceipt() {
        reject("INBOUND_NOT_FOUND");
        when(repository.lockReceipt(1)).thenReturn(new InboundReassignmentRepository.Receipt(2, "COMPLETED"));
        reject("INBOUND_NOT_PROCESSING");
        when(repository.lockReceipt(1)).thenReturn(new InboundReassignmentRepository.Receipt(2, "WAREHOUSE_PROCESSING"));
        reject("INBOUND_OWNERSHIP_CHANGED");
        var owner = new InboundReassignmentRepository.Owner(2, 3, 4, null, null);
        when(repository.lockOwners(1)).thenReturn(List.of(owner, owner));
        reject("INBOUND_OWNERSHIP_CHANGED");
    }

    @ParameterizedTest
    @CsvSource({"PENDING,0", "PENDING,2", "ACCEPTED,1"})
    void onlyPendingItemsMustHaveExactlyOneLink(String state, int count) {
        when(repository.lockReceipt(1)).thenReturn(new InboundReassignmentRepository.Receipt(2, "WAREHOUSE_PROCESSING"));
        when(repository.lockOwners(1)).thenReturn(List.of(new InboundReassignmentRepository.Owner(2, 3, 4, null, null)));
        var item = new InboundReassignmentRepository.Item(1, 2, 3, state, "A", 4, 5);
        when(repository.lockItems(1)).thenReturn(List.of(item));
        when(repository.lockActiveAssetLinks(1, item)).thenReturn(List.of(7L, 8L).subList(0, count));
        reject("INBOUND_ASSET_LOCK_CONFLICT");
    }

    private void reject(String code) {
        assertThat(assertThrows(InboundFailure.class, () -> service.inspect(actor, 1)).code()).isEqualTo(code);
        verifyNoInteractions(db);
    }
}
