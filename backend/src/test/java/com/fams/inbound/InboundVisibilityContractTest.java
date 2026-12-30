package com.fams.inbound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.InboundActorContext;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.ObjectMapper;

class InboundVisibilityContractTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final InboundTransitionRepository rows = mock(InboundTransitionRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);

    @BeforeEach
    void authenticated() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(actor.requestId()).thenReturn(UUID.randomUUID());
        when(current.id()).thenReturn(2L);
    }

    @Test
    void inventoryLookupRequiresAdminAndSingleSubmittedLine() {
        var port = new InventoryInboundPort(rows, actors);
        assertThatThrownBy(() -> port.find(actor, "R", "A")).hasMessage("Inventory administrator required");
        assertThatThrownBy(() -> port.context(actor, 1, 3)).hasMessage("Inventory administrator required");
        verifyNoInteractions(rows);
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        assertThat(port.find(actor, "R", "A")).isNull();
        when(rows.findSubmittedItem("R", "A")).thenReturn(new InboundTransitionRepository.SubmittedItem(1, 3));
        when(rows.lockSubmittedReceipt(1)).thenReturn(new InboundTransitionRepository.SubmittedReceipt(4, "COMPLETED"));
        var line = new InboundTransitionRepository.SubmittedAssetLine("A", 5, "ACTIVE", "ACCEPTED", true);
        when(rows.lockSubmittedAssetLines(1, 3)).thenReturn(List.of(line, line)).thenReturn(List.of(line));
        assertThat(port.find(actor, "R", "A")).isNull();
        assertThat(port.find(actor, "R", "A")).isEqualTo(
                new InventoryInboundPort.Context("1", 4, "COMPLETED", "3", "A", 5, "ACTIVE", "ACCEPTED", true));
    }

    @Test
    void attachmentReadAndWriteRecheckStatusAndCurrentOwnership() throws Exception {
        var access = new InboundAttachmentPort(db);
        Set<Role> warehouse = Set.of(Role.WAREHOUSE_OPERATOR);
        assertThatThrownBy(() -> access.requireReaderLocked(2, warehouse, 1)).isInstanceOf(InboundFailure.class);
        var receipt = mock(ResultSet.class);
        when(receipt.getLong("creator_account_id")).thenReturn(3L);
        when(receipt.getString("receipt_status")).thenReturn("DRAFT");
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(receipt, 0)))
                .when(db).query(contains("FROM fams_inbound_receipt"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        assertThatThrownBy(() -> access.requireReaderLocked(2, warehouse, 1)).isInstanceOf(InboundFailure.class);
        when(receipt.getString("receipt_status")).thenReturn("WAREHOUSE_PROCESSING");
        assertThatCode(() -> access.requireReaderLocked(2, warehouse, 1)).doesNotThrowAnyException();
        when(db.queryForList(contains("SELECT processor_account_id"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(2L, 3L)).thenReturn(List.of(3L)).thenReturn(List.of(2L));
        assertThatThrownBy(() -> access.requireUploadAccess(2, 1)).hasMessage("INBOUND_ATTACHMENT_READ_ONLY");
        assertThatThrownBy(() -> access.requireWritable(2, 1, 0, true)).hasMessage("INBOUND_ATTACHMENT_READ_ONLY");
        assertThatCode(() -> access.requireWritable(2, 1, 0, true)).doesNotThrowAnyException();
    }

    @Test
    void replacementLookupHidesMissingReceiptsButPropagatesConflicts() {
        var inbound = mock(InboundService.class);
        var port = new FactoryReplacementInboundPort(inbound, actors, db, rows, Clock.systemUTC());
        assertThatThrownBy(() -> port.context(actor, "source")).hasMessage("INBOUND_RECEIPT_NOT_FOUND");
        assertThatThrownBy(() -> port.create(actor, UUID.randomUUID(), 1, 2, 3, 4, 5, LocalDate.EPOCH, 6, 7, 8, 9))
                .hasMessage("INBOUND_REPLACEMENT_WAREHOUSE_REQUIRED");
        when(current.has(Role.ASSET_ADMIN)).thenReturn(true);
        when(rows.replacementReceiptCandidates("source")).thenReturn(List.of(1L));
        when(inbound.readDetailInTransaction(any(InboundActorContext.Actor.class), eq(1L)))
                .thenThrow(InboundFailure.missing()).thenThrow(InboundFailure.conflict("INBOUND_VERSION_CONFLICT"));
        assertThat(port.context(actor, "source")).isNull();
        assertThatThrownBy(() -> port.context(actor, "source")).hasMessage("INBOUND_VERSION_CONFLICT");
    }

    @Test
    void otherProcessorCannotDeclareUnavailability() {
        var repository = mock(InboundReassignmentRepository.class);
        var service = new InboundReassignmentService(db, repository, actors, null, new ObjectMapper(), Clock.systemUTC());
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(repository.lockReceipt(1)).thenReturn(new InboundReassignmentRepository.Receipt(2, "WAREHOUSE_PROCESSING"));
        when(repository.lockOwners(1)).thenReturn(List.of(new InboundReassignmentRepository.Owner(1, 9, 0, null, null)));
        var input = new InboundReassignmentController.Unavailability(0L, "无法继续");
        var error = assertThrows(InboundFailure.class, () -> service.declareUnavailable(actor, 1, 2, "key", input));
        assertThat(error.code()).isEqualTo("INBOUND_FORBIDDEN");
        verifyNoInteractions(db);
    }

    @Test
    void errorResponseAlwaysIncludesCorrelationIdAndActiveLinksAreDetected() {
        var request = new MockHttpServletRequest();
        var errors = new InboundErrorHandler();
        assertThat(errors.failure(InboundFailure.missing(), request).getBody().getRequestId()).isNotNull();
        var id = UUID.randomUUID();
        request.setAttribute("fams.request.id", id);
        assertThat(errors.failure(InboundFailure.missing(), request).getBody().getRequestId()).isEqualTo(id);
        var repository = new InboundTransitionRepository(db);
        when(db.queryForList(contains("fams_asset_business_lock"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(2L));
        assertThat(repository.hasActiveAssetLink(1)).isTrue();
    }
}
