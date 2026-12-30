package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.ObjectMapper;

class ScanVisibilityGuardTest {
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final AssetRepository repository = mock(AssetRepository.class);
    private final AssetSecretCodec codec = mock(AssetSecretCodec.class);
    private final AssetLookupService service = new AssetLookupService(actors, repository, null,
            new ObjectMapper(), codec, null, null);

    @Test
    void nonBusinessIdentityCannotLookUpTag() {
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(1, "user", 2, 3, Set.of(Role.SYSTEM_ADMIN)));
        hidden("x".repeat(43));
        verifyNoInteractions(codec, repository);
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"ASSET_ADMIN", "EMPLOYEE", "DEPARTMENT_ASSET_MANAGER"})
    void invalidTokenAndMissingAssetRemainIndistinguishable(Role role) {
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(1, "user", 2, 3, Set.of(role)));
        hidden("short");
        verifyNoInteractions(codec, repository);
        String token = "x".repeat(43);
        when(codec.hash(token)).thenReturn("hash");
        when(repository.assetIdByTokenHash("hash")).thenReturn(null);
        hidden(token);
    }

    private void hidden(String token) {
        var error = assertThrows(AssetOperationException.class, () -> service.scan(actor, token));
        assertThat(error.code()).isEqualTo("ASSET_NOT_FOUND");
        assertThat(error.status()).isEqualTo(404);
    }
}
