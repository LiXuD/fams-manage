package com.fams.loan;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class ReturnReassignmentGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetReturnRepository repository = mock(AssetReturnRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final AssetReturnRepository.ReturnRow row = mock(AssetReturnRepository.ReturnRow.class);
    private final AssetReturnService returns = mock(AssetReturnService.class);
    private final AssetReturnReassignmentService service = new AssetReturnReassignmentService(
            db, repository, actors, returns, new ObjectMapper(), Clock.systemUTC());

    @BeforeEach
    void processing() {
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "warehouse", 8, 9, Set.of(Role.WAREHOUSE_OPERATOR)));
        when(repository.lockReturn(1)).thenReturn(row);
        when(row.returnStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(row.processorAccountId()).thenReturn(7L);
        when(row.assetId()).thenReturn(2L);
    }

    @Test
    void inactiveOrUnassignedReturnCannotDeclareUnavailable() {
        when(row.returnStatus()).thenReturn("COMPLETED", "WAREHOUSE_PROCESSING");
        when(row.processorAccountId()).thenReturn(null, 8L);
        reject("RETURN_NOT_PROCESSING");
        reject("RETURN_NOT_PROCESSING");
        reject("RETURN_FORBIDDEN");
    }

    @Test
    void changedOwnershipAndAmbiguousLocksPreventDeclaration() {
        when(row.ownershipVersion()).thenReturn(1L, 0L);
        reject("RETURN_OWNERSHIP_CHANGED");
        reject("RETURN_ASSET_LOCK_CONFLICT");
        when(repository.lockReassignmentVersions(1, 2)).thenReturn(List.of(4L, 5L));
        reject("RETURN_ASSET_LOCK_CONFLICT");
    }

    @Test
    void mismatchedReceiptCannotBeReplayed() {
        when(repository.lockReassignmentReceipt(7, "declareAssetReturnProcessorUnavailable", "k", false))
                .thenReturn(new AssetReturnRepository.Receipt("different", "{}"));
        reject("RETURN_IDEMPOTENCY_CONFLICT");
    }

    private void reject(String code) {
        var input = new AssetReturnUnavailabilityController.Input(0L, "processing unavailable");
        assertThatThrownBy(() -> service.declareUnavailable(actor, 1, 0, "k", input))
                .isInstanceOf(LoanFailure.class).hasMessage(code);
        verifyNoInteractions(db, returns);
    }
}
