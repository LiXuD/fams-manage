package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentEvidencePort;
import com.fams.attachment.AttachmentFormat;
import com.fams.attachment.AttachmentIntake;
import com.fams.attachment.AttachmentStorage;
import com.fams.attachment.MalwareScanner;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class TechnicianInvitationGuardTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RepairReadRepository reads = mock(RepairReadRepository.class);
    private final RepairCollaborationRepository repository = mock(RepairCollaborationRepository.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RepairReadRows.Header row = mock(RepairReadRows.Header.class);
    private final ObjectMapper json = new ObjectMapper();
    private final RepairCollaborationService service = new RepairCollaborationService(
            db, reads, repository, json, Clock.systemUTC(), actors, null,
            new StaticListableBeanFactory().getBeanProvider(AttachmentEvidencePort.class), null);
    private final UUID key = UUID.randomUUID();
    private final RepairCollaborationInput.Invitation input = new RepairCollaborationInput.Invitation(8, "现场排查");

    @BeforeEach
    void pendingRepair() {
        when(actor.requestId()).thenReturn(UUID.randomUUID());
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(7, "admin", 2, 3, Set.of(Role.ASSET_ADMIN)));
        when(reads.lockedHeader(1)).thenReturn(row);
        when(row.id()).thenReturn(1L);
        when(row.repairStatus()).thenReturn("PENDING_ADMIN_DECISION");
    }

    @Test
    void matchingReceiptWinsEvenAfterVersionAdvances() {
        when(row.version()).thenReturn(1L);
        var receipt = new RepairViews.CollaborationRequestReceipt("1", "9", 1);
        String hash = ReflectionTestUtils.invokeMethod(service, "hash", "TECH_INVITE:1", 0L, input);
        when(reads.lockedReceipt(7, "TECH_INVITE:1", key)).thenReturn(
                new RepairReadRows.Receipt(1, hash, json.writeValueAsString(receipt)));
        assertThat(service.invite(actor, 1, 0, key, input)).isEqualTo(receipt);
        org.mockito.Mockito.verifyNoInteractions(db, repository);
    }

    @Test
    void revokedEligibilityStopsBeforeDuplicateCheck() {
        when(repository.lockEligibleTechnician(8)).thenReturn(false);
        assertThatThrownBy(() -> service.invite(actor, 1, 0, key, input))
                .isInstanceOf(RepairFailure.class).hasMessage("REPAIR_TECHNICIAN_NOT_ELIGIBLE");
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.never()).hasActiveInvitation(1, 8);
        org.mockito.Mockito.verifyNoInteractions(db);
    }

    @Test
    void duplicateOnlyWritesRejectionEvents() {
        when(repository.lockEligibleTechnician(8)).thenReturn(true);
        when(repository.hasActiveInvitation(1, 8)).thenReturn(true);
        assertThatThrownBy(() -> service.invite(actor, 1, 0, key, input))
                .isInstanceOf(RepairConflict.class).hasMessage("REPAIR_TECH_ALREADY_INVITED");
        assertThat(org.mockito.Mockito.mockingDetails(db).getInvocations())
                .extracting(call -> call.getArgument(0, String.class))
                .satisfiesExactly(sql -> assertThat(sql).startsWith("INSERT INTO fams_repair_event("),
                        sql -> assertThat(sql).startsWith("INSERT INTO fams_audit_event("));
    }

    @Test
    void absentEvidencePortReturnsEmptyCollectionsAndUnavailableFlag() {
        var time = LocalDateTime.of(2026, 1, 1, 0, 0);
        when(actors.revalidateRepairParticipantLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(8, "tech", 4, 3, Set.of(Role.TECH_ASSISTANT)));
        when(repository.invitationRepair(9)).thenReturn(1L);
        when(repository.lockedInvitation(9)).thenReturn(
                new RepairCollaborationRepository.Invitation(9, 8, 7, "ACTIVE", 0, time));
        when(row.sourceSnapshotJson()).thenReturn("{}");
        when(row.occurredAt()).thenReturn(time);
        var detail = service.get(actor, 9);
        assertThat(detail.photosAvailable()).isFalse();
        assertThat(detail.faultPhotos()).isEmpty();
        assertThat(detail.attachments()).isEmpty();
    }

    @Test
    void participantRoleAndRepairStatusAreRechecked() {
        when(actors.revalidateRepairParticipantLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(8, "user", 2, 3, Set.of(Role.EMPLOYEE)),
                new RequisitionActorContext.Current(8, "tech", 2, 3, Set.of(Role.TECH_ASSISTANT)));
        assertThatThrownBy(() -> service.get(actor, 9)).hasMessage("REPAIR_TECHNICIAN_REQUIRED");
        when(repository.invitationRepair(9)).thenReturn(null, 1L);
        assertThatThrownBy(() -> service.get(actor, 9)).hasMessage("REPAIR_INVITATION_NOT_FOUND");
        var invite = new RepairCollaborationRepository.Invitation(9, 8, 7, "ACTIVE", 1,
                LocalDateTime.of(2026, 1, 1, 0, 0));
        when(repository.lockedInvitation(9)).thenReturn(invite);
        when(row.repairStatus()).thenReturn("CLOSED", "WAREHOUSE_PROCESSING");
        assertThatThrownBy(() -> service.get(actor, 9)).hasMessage("REPAIR_INVITATION_NOT_ACTIVE");
        var opinion = new RepairCollaborationInput.Opinion("设备异常", "现场检查", "REPAIR", Instant.EPOCH, null);
        assertThat(opinion.attachmentIds()).isNull();
        assertThatThrownBy(() -> service.opinion(actor, 9, 0, key, opinion)).hasMessage("REPAIR_INVITATION_CHANGED");
    }

    @Test
    void revokeReplaysBeforeCheckingWhetherInvitationHasEnded() {
        when(repository.invitationRepair(9)).thenReturn(1L);
        var invite = new RepairCollaborationRepository.Invitation(9, 8, 7, "REVOKED", 1,
                LocalDateTime.of(2026, 1, 1, 0, 0));
        when(repository.lockedInvitation(9)).thenReturn(invite);
        var reason = new RepairInput.Reason("已完成协作");
        String hash = ReflectionTestUtils.invokeMethod(service, "hash", "TECH_REVOKE:9", 0L, reason);
        var reply = new RepairViews.CollaborationRequestReceipt("1", "9", 1);
        when(reads.lockedReceipt(7, "TECH_REVOKE:9", key))
                .thenReturn(new RepairReadRows.Receipt(1, hash, json.writeValueAsString(reply)));
        assertThat(service.revoke(actor, 9, 0, key, reason)).isEqualTo(reply);
        verifyNoInteractions(db);
        assertThatThrownBy(() -> service.revoke(actor, 9, 0, UUID.randomUUID(), reason))
                .hasMessage("REPAIR_INVITATION_CHANGED");
    }

    @ParameterizedTest
    @CsvSource({"PENDING_ADMIN_DECISION,EMPLOYEE", "WAREHOUSE_PROCESSING,ASSET_ADMIN"})
    void invitationRequiresPhaseSpecificRole(String status, Role role) {
        when(actors.revalidateLocked(actor)).thenReturn(new RequisitionActorContext.Current(7, "user", 2, 3, Set.of(role)));
        when(row.repairStatus()).thenReturn(status);
        assertThatThrownBy(() -> service.invite(actor, 1, 0, key, input)).hasMessage("REPAIR_INVITER_REQUIRED");
        verifyNoInteractions(repository, db);
    }

    @ParameterizedTest
    @CsvSource({",1", "7,1", "8,2"})
    void notificationsDeduplicateInviterAndProcessor(Long processor, int count) {
        var invitation = mock(RepairCollaborationRepository.Invitation.class);
        when(invitation.inviterAccountId()).thenReturn(7L);
        when(row.processorAccountId()).thenReturn(processor);
        ReflectionTestUtils.invokeMethod(service, "notifyOpinionRecipients", invitation, row, 9L);
        verify(db, times(count)).update(contains("INSERT INTO fams_todo"), any(Object[].class));
    }

    @Test
    void staleAttachmentCannotReachQuarantineRegistration() {
        when(actors.revalidateRepairParticipantLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(8, "tech", 4, 3, Set.of(Role.TECH_ASSISTANT)));
        when(repository.invitationRepair(9)).thenReturn(1L);
        when(repository.lockedInvitation(9)).thenReturn(new RepairCollaborationRepository.Invitation(
                9, 8, 7, "ACTIVE", 1, LocalDateTime.MIN));
        var file = new AttachmentStorage.StoredFile(key, 1, "a".repeat(64));
        var attachment = new AttachmentIntake.QuarantinedAttachment(file, AttachmentFormat.PNG, MalwareScanner.Result.CLEAN);
        assertThatThrownBy(() -> service.registerAttachment(actor, 9, 0, key, "file.png", attachment))
                .hasMessage("REPAIR_INVITATION_CHANGED");
    }
}
