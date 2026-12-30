package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentFormat;
import com.fams.attachment.AttachmentIntake;
import com.fams.attachment.AttachmentRegistry;
import com.fams.attachment.AttachmentStorage;
import com.fams.attachment.AttachmentWriter;
import com.fams.attachment.MalwareScanner;
import com.fams.auth.RequisitionActorContext;
import java.io.InputStream;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class RepairAttachmentPolicyTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private final StaticListableBeanFactory beans = new StaticListableBeanFactory();
    private final RequisitionActorContext.Current current = mock(RequisitionActorContext.Current.class);
    private final AttachmentStorage storage = mock(AttachmentStorage.class);
    private final UUID object = UUID.randomUUID();

    @ParameterizedTest
    @CsvSource({"PNG,UNAVAILABLE,REPAIR_PHOTO_SCAN_UNAVAILABLE", "PNG,INFECTED,REPAIR_PHOTO_REJECTED",
            "PDF,CLEAN,REPAIR_PHOTO_IMAGE_REQUIRED", "PNG,CLEAN,REPAIR_PHOTOS_UNAVAILABLE"})
    void faultEvidenceRequiresCleanImageAndRegistry(AttachmentFormat format, MalwareScanner.Result result,
            String expected) {
        var service = new RepairService(db, null, null, json, Clock.systemUTC(), null, null, null,
                null, null, beans.getBeanProvider(AttachmentRegistry.class), null, null);
        var upload = attachment(format, result);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(service,
                "registerFaultAttachment", upload, 1L, 2L, current, "file"))
                .isInstanceOf(RepairFailure.class).hasMessage(expected);
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @CsvSource({"UNAVAILABLE,503", "INFECTED,422", "CLEAN,503"})
    void opinionEvidenceDistinguishesUnavailabilityFromRejection(MalwareScanner.Result result, int status) {
        var service = new RepairCollaborationService(db, null, null, json, Clock.systemUTC(), null,
                null, null, beans.getBeanProvider(AttachmentRegistry.class));
        var upload = attachment(AttachmentFormat.PNG, result);
        var error = assertThrows(RepairFailure.class, () -> ReflectionTestUtils.invokeMethod(service,
                "registerOpinionAttachment", upload, 1L, 2L, current, "file"));
        assertThat(error.status()).isEqualTo(status);
        verifyNoInteractions(db);
    }

    @Test
    void conflictRemovesOnlyNewQuarantineObjectAndRetainsConflictDetails() throws Exception {
        var collaboration = mock(RepairCollaborationService.class);
        var writer = mock(AttachmentWriter.class);
        var upload = attachment(AttachmentFormat.PNG, MalwareScanner.Result.CLEAN);
        doAnswer(call -> call.<Function<AttachmentIntake.QuarantinedAttachment, ?>>getArgument(3).apply(upload))
                .when(writer).write(anyString(), anyString(), any(), any());
        var service = new RepairCollaborationPhotoService(collaboration, writer, storage, null);
        var actor = mock(RequisitionActorContext.Actor.class);
        var key = UUID.randomUUID();
        var conflict = new RepairConflict("STALE", Map.of("version", "3"));
        when(collaboration.registerAttachment(actor, 1, 2, key, "file", upload)).thenThrow(conflict);
        var result = assertThrows(RepairConflict.class, () -> service.upload(actor, 1, 2, key,
                "file", "image/png", InputStream.nullInputStream()));
        assertThat(result.fields()).containsEntry("version", "3");
        verify(storage).delete(eq(object));
    }

    private AttachmentIntake.QuarantinedAttachment attachment(AttachmentFormat format, MalwareScanner.Result scan) {
        var file = new AttachmentStorage.StoredFile(object, 1, "a".repeat(64));
        return new AttachmentIntake.QuarantinedAttachment(file, format, scan);
    }
}
