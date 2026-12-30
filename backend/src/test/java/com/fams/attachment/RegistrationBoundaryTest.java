package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;

class RegistrationBoundaryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AttachmentRegistry registry = new AttachmentRegistry(db, Clock.systemUTC());

    @Test
    void invalidMetadataStopsBeforeReadingContentOrLockingScope() {
        invalid(null, 1, 0, 1, "a");
        invalid(" ", 1, 0, 1, "a");
        invalid("B".repeat(41), 1, 0, 1, "a");
        invalid("B", 0, 0, 1, "a");
        invalid("B", 1, -1, 1, "a");
        invalid("B", 1, 0, 0, "a");
        invalid("B", 1, 0, 1, null);
        invalid("B", 1, 0, 1, " ");
        invalid("B", 1, 0, 1, "a".repeat(256));
        invalid("B", 1, 0, 1, "a\0b");
        verifyNoInteractions(db);
    }

    private void invalid(String type, long id, long version, long actor, String name) {
        assertThatThrownBy(() -> registry.register(type, id, version, actor, name, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Attachment registration metadata is invalid");
    }

    @ParameterizedTest
    @CsvSource({"PNG,0,64", "JPG,10485761,64", "PDF,20971521,64", "PDF,20971520,63", "WEBP,10485760,65"})
    void invalidSizeOrDigestNeverClaimsQuota(AttachmentFormat format, long size, int length) {
        var file = new AttachmentStorage.StoredFile(UUID.randomUUID(), size, "a".repeat(length));
        var upload = new AttachmentIntake.QuarantinedAttachment(file, format, null);
        assertThatThrownBy(() -> registry.register("B".repeat(40), 1, 0, 1, "a".repeat(255), upload))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Attachment content metadata is invalid");
        verifyNoInteractions(db);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 60001})
    void invalidTimeoutCannotCreateScanner(int timeout) {
        assertThatThrownBy(() -> new ClamdScanner("localhost", 1, timeout))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("timeout");
    }

    @Test
    void missingOrShortSigningConfigurationFailsAtStartup() {
        assertThatThrownBy(() -> new AttachmentGrantSigner(null, Clock.systemUTC()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AttachmentGrantSigner("x".repeat(31), Clock.systemUTC()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
