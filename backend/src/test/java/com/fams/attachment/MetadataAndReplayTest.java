package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fams.auth.AttachmentReaderContext;
import com.fams.auth.Role;
import java.io.ByteArrayInputStream;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class MetadataAndReplayTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AttachmentReaderContext actors = mock(AttachmentReaderContext.class);
    private final AttachmentBusinessPort business = mock(AttachmentBusinessPort.class);
    private final AttachmentStorage storage = mock(AttachmentStorage.class);
    private final UUID object = UUID.randomUUID();

    @Test
    void missingOwnerUnknownBusinessAndDeletedObjectAreIndistinguishable() throws Exception {
        var service = service();
        missing(service);
        var scope = scope("UNKNOWN");
        missing(service);
        when(scope.getString("business_type")).thenReturn("INBOUND");
        missing(service);
        verifyNoInteractions(storage);
    }

    @Test
    void changedObjectLengthCannotBeServedWithAnEarlierGrant() throws Exception {
        var service = service();
        scope("INBOUND");
        var row = mock(ResultSet.class);
        when(row.getString("scan_status")).thenReturn("CLEAN");
        when(row.getLong("size_bytes")).thenReturn(2L);
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains("SELECT original_filename"), ArgumentMatchers.<RowMapper<?>>any(),
                        eq(object.toString()));
        var url = service.grant(object).url();
        var token = url.substring(url.indexOf("grant=") + 6);
        when(storage.open(object)).thenReturn(new ByteArrayInputStream(new byte[1]));
        assertThatThrownBy(() -> service.read(object, token)).hasMessage("ATTACHMENT_CONTENT_CHANGED");
    }

    private AttachmentReadService service() {
        when(actors.requireReaderLocked()).thenReturn(
                new AttachmentReaderContext.Reader(1, Set.of(Role.WAREHOUSE_OPERATOR), 2, 3, Instant.MAX));
        when(business.businessType()).thenReturn("INBOUND");
        return new AttachmentReadService(db, actors, business, storage, Clock.systemUTC(),
                "fixture-only-attachment-key-material");
    }

    private ResultSet scope(String type) throws Exception {
        var scope = mock(ResultSet.class);
        when(scope.getString("business_type")).thenReturn(type);
        when(scope.getLong("business_id")).thenReturn(1L);
        doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(scope, 0)))
                .when(db).query(contains("SELECT business_type"), ArgumentMatchers.<RowMapper<?>>any(),
                        eq(object.toString()));
        return scope;
    }

    private void missing(AttachmentReadService service) {
        var error = assertThrows(AttachmentAccessFailure.class, () -> service.grant(object));
        assertThat(error.code()).isEqualTo("ATTACHMENT_NOT_FOUND");
        assertThat(error.status()).isEqualTo(404);
    }

    @Test
    void uploadReplayAlsoBindsBusinessMimeAndLength() {
        var keys = new AttachmentUploadKeys(db);
        var original = new AttachmentUploadKeys.UploadReceipt(object.toString(), "ASSET", 1, 2, "file",
                "image/png", "digest", 3, "PNG", "CLEAN", null, null);
        doReturn(List.of(original)).when(db).query(contains("FROM fams_attachment_upload_key"),
                ArgumentMatchers.<RowMapper<?>>any(), any(Object[].class));
        assertThrows(AttachmentUploadConflict.class, () -> replay(keys, "OTHER", "image/png", 3));
        assertThrows(AttachmentUploadConflict.class, () -> replay(keys, "ASSET", "image/jpeg", 3));
        assertThrows(AttachmentUploadConflict.class, () -> replay(keys, "ASSET", "image/png", 4));
        var result = assertThrows(AttachmentUploadKeys.Replay.class, () -> replay(keys, "ASSET", "image/png", 3));
        assertThat(result.attachment().file().id()).isEqualTo(object);
    }

    private void replay(AttachmentUploadKeys keys, String type, String mime, long size) {
        var file = new AttachmentStorage.StoredFile(UUID.randomUUID(), size, "digest");
        var upload = new AttachmentIntake.QuarantinedAttachment(file, AttachmentFormat.PNG, MalwareScanner.Result.CLEAN);
        keys.replay(4, "key", type, 1, 2, "file", mime, upload);
    }
}
