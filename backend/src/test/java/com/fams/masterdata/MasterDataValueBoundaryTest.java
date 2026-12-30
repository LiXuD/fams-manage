package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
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

import com.fams.auth.OperationLogAccess;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class MasterDataValueBoundaryTest {
    private final ObjectMapper json = new ObjectMapper();
    private final IdentityImportParser parser = new IdentityImportParser();

    @ParameterizedTest
    @org.junit.jupiter.params.provider.NullSource
    @ValueSource(strings = {" ", "other", "\"\""})
    void invalidOrEmptyCsvIsRejected(String csv) {
        assertThatThrownBy(() -> parser.parse(csv)).isInstanceOf(MasterDataOperationException.class);
    }

    @Test
    void negativeVersionsCannotBecomeCreateRequests() {
        String csv = IdentityImportParser.HEADER + "\rEMPLOYEE,UPDATE,E1,Name,,O1,,";
        assertThatThrownBy(() -> parser.parse(csv + "-1")).hasMessageContaining("expectedVersion");
        assertThat(parser.parse(csv + "\"0\"")).hasSize(1);
    }

    @Test
    void optionalAndRequiredMissingFieldsStayDistinct() {
        Long version = ReflectionTestUtils.invokeMethod(parser, "version", null, 1);
        String blank = ReflectionTestUtils.invokeMethod(parser, "emptyToNull", (Object) null);
        assertThat(version).isNull();
        assertThat(blank).isNull();
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(parser, "required", null, "code", 1))
                .isInstanceOf(MasterDataOperationException.class);
    }

    @Test
    void employeePhoneDataIsDefensivelyCopiedOnInputAndRead() {
        byte[] data = {1, 2};
        var row = new NewEmployeeRow("E", "E", "Name", 1, data, data, 2, Instant.EPOCH);
        data[0] = 0;
        row.getPhoneCiphertext()[1] = 0;
        row.getPhoneLookupHash()[1] = 0;
        assertThat(row.getPhoneCiphertext()).containsExactly(1, 2);
        assertThat(row.getPhoneLookupHash()).containsExactly(1, 2);
        var absent = new NewEmployeeRow("E", "E", "Name", 1, null, null, 2, Instant.EPOCH);
        assertThat(absent.getPhoneCiphertext()).isNull();
        assertThat(absent.getPhoneLookupHash()).isNull();
    }

    @Test
    void auditRedactionTraversesArraysAndPreservesNonTextValues() {
        var masker = new OperationLogMasker(json);
        assertThat(masker.mask("""
                [{"nested":[{"token":"private","phone":"13800000001"},true,3]}]
                """)).containsEntry("detail", List.of(Map.of("nested",
                        List.of(Map.of("token", "***", "phone", "138****0001"), true, 3))));
    }

    @Test
    void blankFiltersStillRequirePermissionAndMissingCountDefaultsToZero() {
        var db = mock(JdbcTemplate.class);
        var access = mock(OperationLogAccess.class);
        var service = new OperationLogService(db, access, json);
        when(db.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(null);
        var page = service.list(new OperationLogService.Query(1, 10, " ", " ", null, null));
        assertThat(page.getTotal()).isZero();
        verify(access).require();
    }

    @Test
    void headerAndGeneratedRequestIdsAreStableWithinRequest() {
        var request = new MockHttpServletRequest();
        UUID id = UUID.randomUUID();
        request.addHeader("X-Request-Id", id.toString());
        assertThat(RequestIds.from(request)).isEqualTo(id);
        var generated = new MockHttpServletRequest();
        assertThat(RequestIds.from(generated)).isNotNull().isEqualTo(RequestIds.from(generated));
    }

    @Test
    void omittedHistoricalValueRetainsEmptyFieldEncoding() {
        var fingerprint = new MasterDataFingerprint("fixture");
        assertThat(fingerprint.of("employee", null, "v1")).isEqualTo(fingerprint.of("employee", "", "v1"));
    }

    @Test
    void stalePhoneCorrectionCannotEncryptOrWrite() {
        var db = mock(JdbcTemplate.class);
        var codec = mock(MasterDataPhoneCodec.class);
        assertThat(new MiniPhoneCorrectionAdapter(db, codec).correct(1, 2, "fixture", 3, Instant.EPOCH)).isEmpty();
        verifyNoInteractions(codec);
        verify(db, never()).update(anyString(), any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"ACTIVE,true,false", "ACTIVE,false,true", "DISABLED,true,true"})
    void employeeCheckRequiresBothPhoneValuesAndActiveStatus(String status, boolean supplied, boolean stored)
            throws Exception {
        var db = mock(JdbcTemplate.class);
        var codec = mock(MasterDataPhoneCodec.class);
        var row = mock(ResultSet.class);
        when(row.getString(2)).thenReturn(status);
        when(row.getBytes(3)).thenReturn(stored ? new byte[] {1} : null);
        when(codec.lookupHash("fixture")).thenReturn(supplied ? new byte[] {1} : null);
        org.mockito.Mockito.doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains("mobile_lookup_hash"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        assertThat(new MiniEmployeeIdentityAdapter(db, codec).verify(1, "fixture")).isEmpty();
    }
}
