package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.attachment.AttachmentEvidencePort;
import com.fams.auth.RequisitionActorContext;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class RepairEvidencePolicyTest {
    private final StaticListableBeanFactory beans = new StaticListableBeanFactory();
    private final RepairFactoryEvidenceController uploads = new RepairFactoryEvidenceController(
            mock(RequisitionActorContext.class), beans.getBeanProvider(RepairFactoryEvidenceService.class));
    private final UUID key = UUID.randomUUID();

    @Test
    void filenameAndDeclaredTypeAreValidatedTogetherBeforeOpeningStorage() {
        reject(null, "image/png");
        reject("", "image/png");
        reject("a".repeat(256), "image/png");
        reject("a/b", "image/png");
        reject("a\\b", "image/png");
        reject("a\nb", "image/png");
        reject("a", null);
        reject("a", "text/plain");
        reject("a", "image/jpeg");
    }

    private void reject(String name, String type) {
        assertThatThrownBy(() -> upload(name, type, "image/png"))
                .isInstanceOf(RepairFailure.class).hasMessage("REPAIR_FACTORY_EVIDENCE_REJECTED");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"image/png", "application/octet-stream"})
    void allowedPartCannotBypassMissingStorage(String mime) {
        assertThatThrownBy(() -> upload("a.png", "image/png", mime))
                .isInstanceOf(RepairFailure.class).hasMessage("REPAIR_FACTORY_EVIDENCE_UNAVAILABLE");
    }

    private void upload(String name, String type, String mime) throws Exception {
        var part = new MockMultipartFile("file", "blob", mime, new byte[] {1});
        uploads.upload(1, 2, 3, key, 4, 5, 6, 7, "FAULT", name, type, part);
    }

    @Test
    void opinionRequiresValidResultTimeAndUniqueCleanAttachments() {
        var current = mock(RequisitionActorContext.Current.class);
        when(current.id()).thenReturn(3L);
        String invalid = "REPAIR_OPINION_INVALID";
        rejectOpinion(current, "OTHER", Instant.EPOCH, List.of(), invalid);
        rejectOpinion(current, "RESTORED", Instant.EPOCH.plusNanos(1), List.of(), invalid);
        rejectOpinion(current, "RESTORED", Instant.EPOCH.plusMillis(2001), List.of(), invalid);
        rejectOpinion(current, "RESTORED", Instant.EPOCH, List.of(key, key), invalid);
        String unavailable = "REPAIR_OPINION_ATTACHMENT_INVALID";
        rejectOpinion(current, "RESTORED", Instant.EPOCH, List.of(key), unavailable);
        var evidence = mock(AttachmentEvidencePort.class);
        beans.addBean("evidence", evidence);
        rejectOpinion(current, "RESTORED", Instant.EPOCH, List.of(key), unavailable);
        when(evidence.clean("REPAIR_TECH", 1, 3, key)).thenReturn(true);
        assertThatCode(() -> check(current, "RESTORED", Instant.EPOCH.plusSeconds(2), List.of(key)))
                .doesNotThrowAnyException();
    }

    private void rejectOpinion(RequisitionActorContext.Current current, String result, Instant time,
            List<UUID> attachments, String code) {
        assertThatThrownBy(() -> check(current, result, time, attachments))
                .isInstanceOf(RepairFailure.class).hasMessage(code);
    }

    private void check(RequisitionActorContext.Current current, String result, Instant time, List<UUID> attachments) {
        var service = new RepairCollaborationService(null, null, null, new ObjectMapper(),
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), null, null,
                beans.getBeanProvider(AttachmentEvidencePort.class), null);
        var input = new RepairCollaborationInput.Opinion("现场检查", "更换部件", result, time, attachments);
        ReflectionTestUtils.invokeMethod(service, "checkOpinion", input, 1L, current);
    }
}
