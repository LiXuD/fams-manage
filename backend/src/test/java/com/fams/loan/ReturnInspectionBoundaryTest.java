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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class ReturnInspectionBoundaryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AssetReturnRepository repository = mock(AssetReturnRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final AssetReturnRepository.ReturnRow row = mock(AssetReturnRepository.ReturnRow.class);

    @ParameterizedTest
    @CsvSource({"false,,,", "false,' ',,", "true,,1,", "true,,,2", "true,,,"})
    void missingReturnCannotIncludeStorageTargetAndPhysicalInspectionNeedsCode(
            boolean missing, String observed, Long warehouse, Long location) {
        var service = new AssetReturnService(db, repository, new ObjectMapper(), Clock.systemUTC(),
                actors, null, null, null, null);
        var input = new AssetReturnController.Inspection(missing ? "MISSING" : "NORMAL",
                observed, "核对", warehouse, null, location, null, 1, 1, null);
        String code = !missing ? "RETURN_PHYSICAL_REQUIRED" : warehouse != null || location != null
                ? "RETURN_MISSING_TARGET_INVALID" : "RETURN_MISSING_LOSS_FACTS_REQUIRED";
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service, "verifyInspectedTarget", missing, input, row))
                .isInstanceOf(LoanFailure.class).hasMessage(code);
        verifyNoInteractions(db, repository);
    }

    @Test
    void staleAssetOrAmbiguousLockCannotProduceReassignmentSnapshot() {
        var service = new AssetReturnReassignmentService(db, repository, actors, null, new ObjectMapper(), Clock.systemUTC());
        when(actors.revalidateLocked(actor)).thenReturn(new RequisitionActorContext.Current(1, "admin", 2, 3,
                Set.of(Role.ASSET_ADMIN)));
        when(repository.lockReturn(4)).thenReturn(row);
        when(row.id()).thenReturn(4L);
        when(row.assetId()).thenReturn(5L);
        when(row.returnStatus()).thenReturn("WAREHOUSE_PROCESSING");
        when(row.processorAccountId()).thenReturn(6L);
        when(repository.lockAsset(5)).thenReturn(state(1, "IN_USE", "NORMAL"), state(0, "IN_STOCK", "NORMAL"),
                state(0, "IN_USE", "LOST"), state(0, "IN_USE", "NORMAL"));
        for (int attempt = 0; attempt < 3; attempt++) {
            assertThatThrownBy(() -> service.inspect(actor, 4)).hasMessage("RETURN_ASSET_CHANGED");
        }
        when(repository.lockReassignmentVersions(4, 5)).thenReturn(List.of(1L, 2L));
        assertThatThrownBy(() -> service.inspect(actor, 4)).hasMessage("RETURN_ASSET_LOCK_CONFLICT");
        verifyNoInteractions(db);
    }

    private AssetReturnRepository.AssetState state(long version, String lifecycle, String exception) {
        return new AssetReturnRepository.AssetState(1L, "PERSONAL", 3L, null, lifecycle, exception, "ACTIVE", 1L, version, "A");
    }
}
