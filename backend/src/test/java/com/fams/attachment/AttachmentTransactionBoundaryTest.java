package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.UnexpectedRollbackException;

class AttachmentTransactionBoundaryTest {
    private final AttachmentStorage storage = mock(AttachmentStorage.class);
    private final AttachmentIntake intake = mock(AttachmentIntake.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final AttachmentWriter writer = new AttachmentWriter(storage, intake, transactions);
    private final UUID id = UUID.randomUUID();
    private final InputStream bytes = InputStream.nullInputStream();

    @Test
    void correctionNeedsOriginalAndBoundedReasonBeforeScopeLock() {
        var db = mock(JdbcTemplate.class);
        var registry = new AttachmentRegistry(db, Clock.systemUTC());
        for (String reason : new String[] {null, " ", "字".repeat(501)}) {
            assertThrows(IllegalArgumentException.class, () ->
                    registry.registerCorrection("ASSET", 1, 0, 2, "a", null, id, reason));
        }
        assertThrows(IllegalArgumentException.class, () ->
                registry.registerCorrection("ASSET", 1, 0, 2, "a", null, null, "说明"));
        verifyNoInteractions(db);
    }

    @Test
    void uncertainCommitNeverRemovesPossiblyReferencedObject() throws Exception {
        var transaction = received();
        var uncertain = new TransactionSystemException("commit outcome unknown");
        doThrow(uncertain).when(transactions).commit(transaction);
        assertThatThrownBy(() -> writer.write("a", "image/png", bytes, upload -> "ok")).isSameAs(uncertain);
        verifyNoInteractions(storage);
    }

    @Test
    void definiteRollbackCleansUpAndPreservesSecondaryFailure() throws Exception {
        var transaction = received();
        var rollback = new UnexpectedRollbackException("rolled back");
        var cleanup = new IOException("unavailable");
        doThrow(rollback).when(transactions).commit(transaction);
        doThrow(cleanup).when(storage).delete(id);
        var thrown = assertThrows(UnexpectedRollbackException.class,
                () -> writer.write("a", "image/png", bytes, upload -> "ok"));
        assertThat(thrown).isSameAs(rollback);
        assertThat(thrown.getSuppressed()).containsExactly(cleanup);
        verify(storage).delete(id);
    }

    @Test
    void beginFailureDoesNotPretendRegistrationWasRejected() throws Exception {
        received();
        var failure = new IllegalStateException("begin failed");
        when(transactions.getTransaction(any())).thenThrow(failure);
        assertThatThrownBy(() -> writer.write("a", "image/png", bytes, upload -> "ok")).isSameAs(failure);
        verifyNoInteractions(storage);
    }

    private TransactionStatus received() throws IOException {
        var transaction = mock(TransactionStatus.class);
        when(transactions.getTransaction(any())).thenReturn(transaction);
        var file = new AttachmentStorage.StoredFile(id, 1, "a".repeat(64));
        when(intake.receive("a", "image/png", bytes)).thenReturn(
                new AttachmentIntake.QuarantinedAttachment(file, AttachmentFormat.PNG, MalwareScanner.Result.CLEAN));
        return transaction;
    }
}
