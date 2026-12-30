package com.fams.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentEvidencePort;
import com.fams.auth.RequisitionActorContext;
import com.fams.repair.InventoryRepairPort;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import tools.jackson.databind.ObjectMapper;

class InventoryUploadRaceTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AttachmentEvidencePort evidence = mock(AttachmentEvidencePort.class);

    @ParameterizedTest
    @CsvSource({"false,false,false", "true,true,false", "true,false,true"})
    void cleanupRechecksScopeAndConcurrentSubmission(boolean live, boolean submitted, boolean discard) throws Exception {
        var row = mock(java.sql.ResultSet.class);
        when(row.getLong("id")).thenReturn(1L);
        when(row.getLong("task_id")).thenReturn(2L);
        when(row.getString("client_event_id")).thenReturn("event");
        org.mockito.Mockito.doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains("NOT EXISTS"), ArgumentMatchers.<RowMapper<?>>any(), any(Instant.class), eq(1));
        when(db.queryForList(contains("FROM fams_inventory_upload_scope"), eq(Long.class), any(Object[].class)))
                .thenReturn(live ? List.of(1L) : List.of());
        when(db.queryForList(contains("FROM fams_inventory_observation"), eq(Long.class), any(Object[].class)))
                .thenReturn(submitted ? List.of(3L) : List.of());
        var transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        new InventoryUploadRetention(db, evidence, Clock.systemUTC(), transactions).expire(1);
        verify(evidence, times(discard ? 1 : 0)).discard("INVENTORY_EVENT", 1, "UPLOAD_ABANDONED");
        verify(db, times(discard ? 1 : 0)).update(contains("SET discarded_at"), any(Object[].class));
    }

    @Test
    void missingPhotoScopeAndEmptyRepairEvidenceDoNotOpenStorage() {
        var actor = mock(RequisitionActorContext.Actor.class);
        var photos = new InventoryPhotoReadService(mock(RequisitionActorContext.class), null, evidence, db);
        assertThatThrownBy(() -> photos.list(actor, 1, UUID.randomUUID())).hasMessage("INVENTORY_PHOTO_NOT_FOUND");
        var repairs = mock(InventoryRepairPort.class);
        when(repairs.evidence(actor, 1, 2)).thenReturn(mock(InventoryRepairPort.Evidence.class));
        var reader = new InventoryRepairPhotoReadService(repairs, evidence, db, new ObjectMapper());
        assertThat(reader.list(actor, 1, 2)).isEmpty();
        verifyNoInteractions(evidence);
    }
}
