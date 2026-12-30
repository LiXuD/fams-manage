package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AttachmentFormatBoundaryTest {
    private static final byte[] HEADER = "RIFF0000WEBP".getBytes(StandardCharsets.US_ASCII);

    @Test
    void allMetadataIsRequired() {
        invalid(null, "image/webp", HEADER, 12);
        invalid("a.webp", null, HEADER, 12);
        invalid("a.webp", "image/webp", null, 12);
        invalid("a.webp", "image/webp", HEADER, 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"RIFF", "OTHER000WEBP", "RIFF0000WAVE"})
    void webpRequiresBothMarkersAtTheirExpectedOffsets(String prefix) {
        invalid("a.webp", "image/webp", prefix.getBytes(StandardCharsets.US_ASCII), 12);
    }

    @Test
    void webpAcceptsExactLimitAndMixedCaseExtension() {
        long maximum = 10L * 1024 * 1024;
        assertThat(AttachmentFormat.validate("a.WeBp", "image/webp", HEADER, maximum))
                .isEqualTo(AttachmentFormat.WEBP);
        invalid("a.webp", "image/webp", HEADER, maximum + 1);
        invalid("a.webp", "image/png", HEADER, maximum);
    }

    private void invalid(String name, String mime, byte[] header, long size) {
        assertThrows(IllegalArgumentException.class, () -> AttachmentFormat.validate(name, mime, header, size));
    }
}
