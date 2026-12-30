package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentStorage;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.proxy.ProxyReceiptPort;
import com.fams.proxy.ProxyViews;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class ProxyEvidenceIntegrityTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ProxyConfirmationRepository repository = mock(ProxyConfirmationRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final ProxyReceiptPort repairs = mock(ProxyReceiptPort.class);
    private final StaticListableBeanFactory providers = new StaticListableBeanFactory();
    private final AttachmentStorage storage = mock(AttachmentStorage.class);
    private final ProxyViews.ConfirmationRow draft = mock(ProxyViews.ConfirmationRow.class);
    private final UUID object = UUID.randomUUID();
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void currentDraft() {
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "operator", 8, 9, Set.of(Role.WAREHOUSE_OPERATOR)));
        when(repairs.businessType()).thenReturn("REPAIR");
        var snapshot = new ProxyViews.RepairSnapshot("REPAIR", "2", "3", "4", 1, 1, "7", 2,
                "A", "5", null, "8", null, null, null, 0L);
        when(repairs.snapshot(actor, 2, 3, true)).thenReturn(snapshot);
        when(draft.businessType()).thenReturn("REPAIR");
        when(draft.businessId()).thenReturn(2L);
        when(draft.itemId()).thenReturn(3L);
        when(draft.businessSnapshotJson()).thenReturn(json.writeValueAsString(snapshot));
        when(draft.creatorAccountId()).thenReturn(7L);
        when(draft.confirmationStatus()).thenReturn("DRAFT");
        when(repository.find(1, false)).thenReturn(draft);
        when(repository.find(1, true)).thenReturn(draft);
    }

    @Test
    void processorCannotSubmitSomeoneElsesDraft() {
        when(draft.creatorAccountId()).thenReturn(9L);
        reject("REQUISITION_FORBIDDEN");
        verify(repository, never()).lockEvidence(1);
    }

    @Test
    void missingStorageDoesNotAllowSubmission() {
        evidence(1);
        reject("PROXY_RECEIPT_EVIDENCE_UNAVAILABLE");
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 20971521})
    void invalidSizeIsRejectedBeforeOpeningObject(long size) {
        providers.addBean("storage", storage);
        evidence(size);
        reject("PROXY_RECEIPT_ATTACHMENT_CHANGED");
        verifyNoInteractions(storage);
    }

    @Test
    void unreadableOrLengthChangedObjectCannotBeSubmitted() throws IOException {
        providers.addBean("storage", storage);
        evidence(2);
        when(storage.open(object)).thenThrow(new IOException("missing"))
                .thenReturn(new ByteArrayInputStream(new byte[1]), new ByteArrayInputStream(new byte[3]));
        reject("PROXY_RECEIPT_EVIDENCE_UNAVAILABLE");
        reject("PROXY_RECEIPT_ATTACHMENT_CHANGED");
        reject("PROXY_RECEIPT_ATTACHMENT_CHANGED");
    }

    private void evidence(long size) {
        var attachment = new ProxyConfirmationRepository.Evidence(object.toString(), "hash", size,
                "receipt", 0, 7, "2026-01-01T00:00:00Z", "CLEAN");
        when(repository.lockEvidence(1)).thenReturn(List.of(attachment));
    }

    private void reject(String code) {
        var service = new RequisitionProxyConfirmationService(db, repository, actors, List.of(repairs),
                json, Clock.systemUTC(), providers.getBeanProvider(AttachmentStorage.class));
        assertThatThrownBy(() -> service.submit(actor, 1, 0, "key"))
                .isInstanceOf(RequisitionFailure.class).hasMessage(code);
        verify(db, atLeastOnce()).update("DELETE FROM fams_idempotency_record WHERE actor_account_id=?"
                + " AND operation_id=? AND idempotency_key=? AND expires_at<=CURRENT_TIMESTAMP(3)",
                7L, "submitProxyConfirmation", "key");
        verifyNoMoreInteractions(db);
    }
}
