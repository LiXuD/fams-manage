package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.Role;
import java.time.Clock;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AssetAttachmentAccessTest {
    private final AssetRepository rows = mock(AssetRepository.class);
    private final AssetAttachmentPort service = new AssetAttachmentPort(rows, Clock.systemUTC());

    @Test
    void roleCheckComesBeforeCardLookup() {
        assertThatThrownBy(() -> service.requireReaderLocked(1, Set.of(Role.EMPLOYEE), 2))
                .hasMessage("ATTACHMENT_FORBIDDEN");
        verifyNoInteractions(rows);
        assertThatThrownBy(() -> service.requireReaderLocked(1, Set.of(Role.ASSET_ADMIN), 2))
                .hasMessage("ATTACHMENT_NOT_FOUND");
    }

    @ParameterizedTest
    @ValueSource(strings = {"DRAFT", "CANCELLED"})
    void privateStagesRemainHiddenFromOtherOperators(String stage) {
        var row = mock(AssetLedgerRow.class);
        when(row.cardStage()).thenReturn(stage);
        when(row.creatorAccountId()).thenReturn(3L);
        when(rows.lock(2)).thenReturn(row);
        assertThatThrownBy(() -> service.requireReaderLocked(1, Set.of(Role.WAREHOUSE_OPERATOR), 2))
                .hasMessage("ATTACHMENT_NOT_FOUND");
        assertThatCode(() -> service.requireReaderLocked(3, Set.of(Role.WAREHOUSE_OPERATOR), 2))
                .doesNotThrowAnyException();
    }

    @Test
    void onlyDraftAndActiveCardsAreWritableAndVersionMustAdvance() {
        var row = mock(AssetLedgerRow.class);
        when(row.creatorAccountId()).thenReturn(1L);
        when(rows.find(2)).thenReturn(row);
        when(rows.lock(2)).thenReturn(row);
        when(row.cardStage()).thenReturn("DRAFT");
        assertThatCode(() -> service.requireUploadAccess(1, 2)).doesNotThrowAnyException();
        when(row.cardStage()).thenReturn("ACTIVE");
        assertThatCode(() -> service.requireWritable(1, 2, 0, true)).doesNotThrowAnyException();
        when(row.cardStage()).thenReturn("CANCELLED");
        assertThat(assertThrows(AssetOperationException.class,
                () -> service.requireWritable(1, 2, 0, true)).code()).isEqualTo("ASSET_ATTACHMENT_READ_ONLY");
        assertThat(assertThrows(AssetOperationException.class, () -> service.registered(1, 2, 0)).code())
                .isEqualTo("ASSET_VERSION_CONFLICT");
    }
}
