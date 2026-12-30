package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class AttachmentEvidenceBoundaryTest {
    private static final String TEST_KEY = "fixture-only-attachment-key-material";
    private static final Clock CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private final UUID id = UUID.randomUUID();
    private final AttachmentGrantSigner.Identity identity = new AttachmentGrantSigner.Identity(id, 1, 2, 3);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AttachmentStorage storage = mock(AttachmentStorage.class);
    private final AttachmentEvidencePort evidence = new AttachmentEvidencePort(db, CLOCK, storage, TEST_KEY);

    @Test
    void grantMustFollowAccountSessionEpochAndAuthorizationVersion() {
        var signer = new AttachmentGrantSigner(TEST_KEY, CLOCK);
        String token = signer.issue(identity).token();
        for (var other : new AttachmentGrantSigner.Identity[] {
                new AttachmentGrantSigner.Identity(id, 4, 2, 3),
                new AttachmentGrantSigner.Identity(id, 1, 4, 3),
                new AttachmentGrantSigner.Identity(id, 1, 2, 4)}) {
            assertThatThrownBy(() -> signer.verify(token, other)).hasMessage("ATTACHMENT_GRANT_INVALID");
        }
        assertThatThrownBy(() -> signer.verify(null, identity)).hasMessage("ATTACHMENT_GRANT_INVALID");
        assertThatThrownBy(() -> signer.verify("x".repeat(257), identity)).hasMessage("ATTACHMENT_GRANT_INVALID");
        var earlier = new AttachmentGrantSigner(TEST_KEY, Clock.offset(CLOCK, java.time.Duration.ofSeconds(-1)));
        assertThatThrownBy(() -> earlier.verify(token, identity)).hasMessage("ATTACHMENT_GRANT_INVALID");
    }

    @Test
    void readRequiresCleanMetadataAndUnchangedContent() throws Exception {
        var row = mock(ResultSet.class);
        when(row.getString("scan_status")).thenReturn("PENDING", "CLEAN");
        when(row.getString("content_sha256")).thenReturn("different");
        when(row.getLong("size_bytes")).thenReturn(2L);
        doAnswer(call -> java.util.List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0))).when(db)
                .query(contains("original_filename"), ArgumentMatchers.<RowMapper<?>>any(), any(Object[].class));
        assertThatThrownBy(() -> evidence.grant("REPAIR", 4, identity)).hasMessage("ATTACHMENT_NOT_CLEAN");
        verifyNoInteractions(storage);
        var token = evidence.grant("REPAIR", 4, identity).token();
        when(storage.open(id)).thenReturn(new ByteArrayInputStream(new byte[1]), new ByteArrayInputStream(new byte[2]));
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> evidence.read("REPAIR", 4, identity, token))
                    .hasMessage("ATTACHMENT_CONTENT_CHANGED");
        }
    }

    @Test
    void discardIsRestrictedAndCleanRequiresExactlyOneLiveObject() {
        assertThatThrownBy(() -> evidence.discard("REPAIR", 4, "EVENT_EXPIRED"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evidence.discard("INVENTORY_EVENT", 4, "OTHER"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(db);
        when(db.queryForObject(contains("SELECT COUNT(*)"), eq(Long.class), any(Object[].class)))
                .thenReturn(null, 0L, 2L, 1L);
        for (boolean expected : new boolean[] {false, false, false, true}) {
            assertThat(evidence.clean("REPAIR", 4, 1, id)).isEqualTo(expected);
        }
    }
}
