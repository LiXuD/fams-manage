package com.fams.repair;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

@Repository
@Profile("fams-product")
class RepairCollaborationRepository {
    private static final String ELIGIBLE_TECHNICIANS = """
            FROM fams_system_account a JOIN fams_employee e ON e.id=a.employee_id
            JOIN fams_organization o ON o.id=e.organization_id
            WHERE a.status='ENABLED' AND a.initial_password_required=FALSE
                AND e.status='ACTIVE' AND o.status='ACTIVE'
                AND EXISTS(SELECT 1 FROM fams_account_role r
                    WHERE r.account_id=a.id AND r.role_code='TECH_ASSISTANT')
            """;
    private static final String ACTIVE_ASSIGNMENTS = """
            FROM fams_repair_invitation i JOIN fams_repair_request r ON r.id=i.repair_id
            WHERE i.technician_account_id=? AND i.invitation_status='ACTIVE'
                AND r.repair_status IN ('PENDING_ADMIN_DECISION','WAITING_WAREHOUSE_CLAIM','WAREHOUSE_PROCESSING')
            """;
    private static final String OPINIONS = """
            SELECT id, invitation_id, judgement, method, opinion_result, occurred_at,
                attachment_ids_json, actor_account_id, actor_username, recorded_at
            FROM fams_repair_opinion WHERE repair_id=?
            """;
    private static final DataClassRowMapper<Invitation> INVITATION = new DataClassRowMapper<>(Invitation.class);
    private static final DataClassRowMapper<BoardInvitation> BOARD_INVITATION = new DataClassRowMapper<>(BoardInvitation.class);
    private static final DataClassRowMapper<Technician> TECHNICIAN = new DataClassRowMapper<>(Technician.class);
    private static final DataClassRowMapper<Assignment> ASSIGNMENT = new DataClassRowMapper<>(Assignment.class);
    private static final DataClassRowMapper<Opinion> OPINION = new DataClassRowMapper<>(Opinion.class);
    private static final DataClassRowMapper<ApprovalPhoto> APPROVAL_PHOTO = new DataClassRowMapper<>(ApprovalPhoto.class);

    private final JdbcTemplate db;

    RepairCollaborationRepository(JdbcTemplate db) {
        this.db = db;
    }

    record Invitation(long id, long technicianAccountId, long inviterAccountId, String invitationStatus,
            long version, LocalDateTime invitedAt) {}

    record BoardInvitation(long id, long technicianAccountId, String technicianUsername, long inviterAccountId,
            String invitationStatus, String reason, long version, LocalDateTime invitedAt,
            LocalDateTime endedAt, String endReason) {}

    record Technician(long id, String username, String name) {}

    record Assignment(long id, long repairId, long version, LocalDateTime invitedAt, String fault,
            String impact, String repairStatus, String sourceSnapshotJson, LocalDateTime occurredAt) {}

    record Opinion(long id, long invitationId, String judgement, String method, String opinionResult,
            LocalDateTime occurredAt, String attachmentIdsJson, long actorAccountId, String actorUsername,
            LocalDateTime recordedAt) {}

    record ApprovalPhoto(String objectId, String contentSha256, String purpose) {}

    boolean hasActiveInvitation(long repairId, long technicianId) {
        return !db.queryForList("""
                SELECT 1 FROM fams_repair_invitation
                WHERE repair_id=? AND technician_account_id=? AND invitation_status='ACTIVE' LIMIT 1
                """, Integer.class, repairId, technicianId).isEmpty();
    }

    boolean hasOpinionAttachment(long invitationId, String objectId) {
        return !db.queryForList("""
                SELECT 1 FROM fams_repair_opinion
                WHERE invitation_id=? AND JSON_CONTAINS(attachment_ids_json,JSON_QUOTE(?)) LIMIT 1
                """, Integer.class, invitationId, objectId).isEmpty();
    }

    long invitationCount(long repairId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_repair_invitation WHERE repair_id=?", Long.class, repairId));
    }

    long opinionCount(long repairId) {
        return Objects.requireNonNull(db.queryForObject(
                "SELECT COUNT(*) FROM fams_repair_opinion WHERE repair_id=?", Long.class, repairId));
    }

    Long invitationRepair(long invitationId) {
        return db.queryForList("SELECT repair_id FROM fams_repair_invitation WHERE id=?", Long.class, invitationId)
                .stream().findFirst().orElse(null);
    }

    Invitation lockedInvitation(long invitationId) {
        return db.queryForObject("""
                SELECT id, technician_account_id, inviter_account_id, invitation_status, version, invited_at
                FROM fams_repair_invitation WHERE id=? FOR UPDATE
                """, INVITATION, invitationId);
    }

    List<BoardInvitation> boardInvitations(long repairId) {
        return db.query("""
                SELECT i.id, i.technician_account_id, a.username AS technician_username, i.inviter_account_id,
                    i.invitation_status, i.reason, i.version, i.invited_at, i.ended_at, i.end_reason
                FROM fams_repair_invitation i JOIN fams_system_account a ON a.id=i.technician_account_id
                WHERE i.repair_id=? ORDER BY i.id DESC LIMIT 100
                """, BOARD_INVITATION, repairId);
    }

    List<Technician> technicians(int size, long offset) {
        return db.query("SELECT a.id,a.username,e.name " + ELIGIBLE_TECHNICIANS + " ORDER BY a.id LIMIT ? OFFSET ?",
                TECHNICIAN, size, offset);
    }

    long technicianCount() {
        return Objects.requireNonNull(db.queryForObject("SELECT COUNT(*) " + ELIGIBLE_TECHNICIANS, Long.class));
    }

    boolean lockEligibleTechnician(long accountId) {
        return !db.queryForList("SELECT a.id " + ELIGIBLE_TECHNICIANS + " AND a.id=? FOR SHARE",
                Long.class, accountId).isEmpty();
    }

    List<Assignment> assignments(long technicianId, int size, long offset) {
        return db.query("""
                SELECT i.id,i.version,i.invited_at,r.id AS repair_id,r.fault,r.impact,r.repair_status,
                    r.source_snapshot_json,r.occurred_at
                """ + ACTIVE_ASSIGNMENTS + " ORDER BY i.id DESC LIMIT ? OFFSET ?",
                ASSIGNMENT, technicianId, size, offset);
    }

    long assignmentCount(long technicianId) {
        return Objects.requireNonNull(
                db.queryForObject("SELECT COUNT(*) " + ACTIVE_ASSIGNMENTS, Long.class, technicianId));
    }

    List<Opinion> boardOpinions(long repairId) {
        return db.query(OPINIONS + " ORDER BY id DESC LIMIT 100", OPINION, repairId);
    }

    List<Opinion> approvalOpinions(long repairId) {
        return db.query(OPINIONS + " ORDER BY id", OPINION, repairId);
    }

    List<ApprovalPhoto> approvalPhotos(long repairId) {
        return db.query("""
                SELECT object_id, content_sha256, purpose FROM fams_repair_photo
                WHERE repair_id=? ORDER BY object_id
                """, APPROVAL_PHOTO, repairId);
    }
}
