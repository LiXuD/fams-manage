package com.fams.loss;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentFormat;
import com.fams.attachment.AttachmentIntake;
import com.fams.attachment.AttachmentRegistry;
import com.fams.attachment.AttachmentStorage;
import com.fams.attachment.MalwareScanner;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class LossReviewBoundaryTest {
    private static final Instant NOW = Instant.parse("2026-12-01T08:00:00Z");
    private static final String FINDINGS = "0123456789";
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final LossReadRepository reads = mock(LossReadRepository.class);
    private final LossReadRepository.Report row = mock(LossReadRepository.Report.class);
    private final RequisitionActorContext actors = mock(RequisitionActorContext.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final UUID key = UUID.randomUUID();
    private final LossService service = new LossService(db, reads, new ObjectMapper(),
            Clock.fixed(NOW, ZoneOffset.UTC), actors, null, null, null, null, null, null, null,
            new StaticListableBeanFactory().getBeanProvider(AttachmentRegistry.class), null);

    @BeforeEach
    void report() {
        when(actors.revalidateLocked(actor)).thenReturn(current);
        when(current.id()).thenReturn(3L);
        when(current.employeeId()).thenReturn(4L);
        when(current.organizationId()).thenReturn(5L);
        when(reads.lockedReport(1)).thenReturn(row);
        when(row.id()).thenReturn(1L);
        when(row.assetId()).thenReturn(2L);
        when(row.processorAccountId()).thenReturn(3L);
        when(row.creatorAccountId()).thenReturn(3L);
    }

    @ParameterizedTest
    @CsvSource({"4,,,false,true", ",4,,false,true", ",,5,true,true", ",,6,true,false", ",,5,false,false"})
    void reportVisibilityIsLimitedToRelevantCustodiansAndManagers(
            Long personal, Long shared, Long department, boolean manager, boolean visible) {
        when(row.creatorAccountId()).thenReturn(8L);
        when(row.responsibleEmployeeId()).thenReturn(personal);
        when(row.sharedResponsibleEmployeeId()).thenReturn(shared);
        when(row.usingOrganizationId()).thenReturn(department);
        when(current.has(Role.DEPARTMENT_ASSET_MANAGER)).thenReturn(manager);
        Runnable check = () -> ReflectionTestUtils.invokeMethod(service, "visible", current, row);
        if (visible) {
            assertThatCode(check::run).doesNotThrowAnyException();
        } else {
            assertThatThrownBy(check::run).hasMessage("LOSS_NOT_VISIBLE");
        }
    }

    @Test
    void followUpRequiresTrimmedFindingsAndChronologicalReview() {
        when(current.has(Role.WAREHOUSE_OPERATOR)).thenReturn(true);
        when(row.reportStatus()).thenReturn("CONFIRMED_LOST");
        when(row.confirmedLostAt()).thenReturn(LocalDateTime.ofInstant(NOW.minusSeconds(60), ZoneOffset.UTC));
        reject(new LossInput.FollowUp(0, NOW, " 123456789 ", "确认复核", null), "LOSS_FOLLOW_UP_EVIDENCE_REQUIRED");
        reject(new LossInput.FollowUp(0, NOW, FINDINGS, " 短 ", null), "LOSS_FOLLOW_UP_EVIDENCE_REQUIRED");
        when(db.queryForObject(contains("fams_business_parameter_state"), eq(String.class)))
                .thenReturn("{\"timezone\":\"UTC\"}");
        reject(new LossInput.FollowUp(0, NOW.minusSeconds(61), FINDINGS, "确认复核", null), "LOSS_REVIEW_DATE_INVALID");
        when(row.lastFollowUpAt()).thenReturn(LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        reject(new LossInput.FollowUp(0, NOW.minusSeconds(1), FINDINGS, "确认复核", null), "LOSS_REVIEW_DATE_INVALID");
        reject(new LossInput.FollowUp(0, NOW, FINDINGS, "确认复核", LocalDate.EPOCH), "LOSS_REVIEW_DATE_INVALID");
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    private void reject(LossInput.FollowUp input, String expected) {
        assertThatThrownBy(() -> service.followUp(actor, 1, 0, key, input)).isInstanceOf(LossFailure.class)
                .hasMessage(expected);
    }

    @ParameterizedTest
    @CsvSource({"PNG,UNAVAILABLE,LOSS_PHOTO_SCAN_UNAVAILABLE", "PNG,INFECTED,LOSS_PHOTO_REJECTED",
            "PDF,CLEAN,LOSS_PHOTO_IMAGE_REQUIRED", "PNG,CLEAN,LOSS_PHOTOS_UNAVAILABLE"})
    void photoRequiresCreatorCleanImageAndStorage(AttachmentFormat format, MalwareScanner.Result scan, String code) {
        when(row.reportStatus()).thenReturn("PENDING_ADMIN_DECISION");
        when(reads.lockedBusinessLocks(2, 1)).thenReturn(List.of(new LossReadRepository.BusinessLock(1L, 1)));
        var file = new AttachmentStorage.StoredFile(UUID.randomUUID(), 128, "a".repeat(64));
        var upload = new AttachmentIntake.QuarantinedAttachment(file, format, scan);
        assertThatThrownBy(() -> service.registerPhoto(actor, 1, 0, key, "sample", upload))
                .isInstanceOf(LossFailure.class).hasMessage(code);
        when(row.creatorAccountId()).thenReturn(7L);
        assertThatThrownBy(() -> service.registerPhoto(actor, 1, 0, key, "sample", upload))
                .hasMessage("LOSS_CREATOR_REQUIRED");
        verifyNoInteractions(db);
    }
}
