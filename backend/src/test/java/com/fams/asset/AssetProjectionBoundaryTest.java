package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.auth.AssetActorContext;
import com.fams.auth.AssetLedgerExportAccess;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.product.contract.model.AssetTagPrintJob;
import com.fams.product.contract.model.ErrorResponse;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentMatchers;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class AssetProjectionBoundaryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void exportRejectsOversizedResultsBeforeFetchingRows() {
        var assets = mock(AssetService.class);
        var repository = mock(AssetRepository.class);
        var access = mock(AssetLedgerExportAccess.class);
        var actor = mock(RequisitionActorContext.Actor.class);
        var service = new AssetLedgerExportService(access, assets, repository, Clock.systemUTC(), json);
        when(repository.count(0, null)).thenReturn(10001L);
        var error = assertThrows(AssetOperationException.class, () -> service.export(actor, null));
        assertThat(error.code()).isEqualTo("ASSET_EXPORT_LIMIT");
        verify(access).require(actor);
        verify(repository, never()).list(0, null, 10000, 0);
    }

    @Test
    void csvQuotesWhitespaceAndEscapesFormulaPrefixAfterSpaces() {
        String blank = ReflectionTestUtils.invokeMethod(AssetLedgerExportService.class, "cell", "  ");
        String formula = ReflectionTestUtils.invokeMethod(AssetLedgerExportService.class, "cell", "  =1");
        assertThat(blank).isEqualTo("\"  \"");
        assertThat(formula).isEqualTo("\"'  =1\"");
    }

    @Test
    void departmentPageDropsLookaheadAndKeepsScope() {
        var actors = mock(RequisitionActorContext.class);
        var actor = mock(RequisitionActorContext.Actor.class);
        var repository = mock(DepartmentAssetRepository.class);
        var service = new DepartmentAssetService(actors, repository);
        when(actors.revalidateLocked(actor)).thenReturn(
                new RequisitionActorContext.Current(1, "user", 2, 3, Set.of(Role.EMPLOYEE)));
        var row = mock(DepartmentAssetRepository.Row.class);
        when(repository.list(3, "SHARED", 21, 20)).thenReturn(java.util.Collections.nCopies(21, row));
        var result = service.list(actor, DepartmentAssetService.Scope.SHARED, 2);
        assertThat(result.items()).hasSize(20);
        assertThat(result.more()).isTrue();
        assertThat(result.departmentManager()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void assetErrorsReuseRequestIdOrGenerateOne(boolean supplied) {
        var request = new MockHttpServletRequest();
        UUID id = UUID.randomUUID();
        if (supplied) {
            request.setAttribute("fams.request.id", id);
        }
        var preferences = new AssetPreferenceController(null, null, request);
        var records = new AssetRelatedRecordsController(null, null, null);
        var attachments = new AssetAttachmentController(null, null, null, null, null, null);
        ResponseEntity<ErrorResponse> response = ReflectionTestUtils.invokeMethod(
                attachments, "failure", 409, "FAILED", "failed", request);
        UUID errorId = ReflectionTestUtils.invokeMethod(new AssetErrorHandler(), "requestId", request);
        UUID filterId = ReflectionTestUtils.invokeMethod(preferences, "requestId");
        var ids = List.of(errorId, filterId, response.getBody().getRequestId(),
                records.invalidParameters(request).getBody().getRequestId());
        assertThat(ids).allMatch(value -> supplied == id.equals(value));
    }

    @Test
    void reprintAllowsAbsentBodyWithoutLosingJobLocation() {
        var service = mock(AssetService.class);
        var actors = mock(AssetActorContext.class);
        var job = mock(AssetTagPrintJob.class);
        when(job.getJobId()).thenReturn("42");
        when(service.reprint(null, 1, 0, null, "key")).thenReturn(job);
        var result = new AssetController(service, actors).reprint("1", "key", 0, null);
        assertThat(result.getHeaders().getLocation().toString()).endsWith("/42");
    }

    @Test
    void inactiveInventoryCardCannotPassEvenAtSameVersion() throws Exception {
        var row = mock(java.sql.ResultSet.class);
        when(row.getString("card_stage")).thenReturn("CANCELLED");
        org.mockito.Mockito.doAnswer(call -> List.of(call.<RowMapper<?>>getArgument(1).mapRow(row, 0)))
                .when(db).query(contains("card_stage"), ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        assertThat(new AssetInventoryReviewPort(db).matchesVersion(1, 0)).isFalse();
        var repairs = new AssetRepairPort(db, json, null, null);
        String label = ReflectionTestUtils.invokeMethod(repairs, "referenceLabel", "SELECT name", 7L);
        assertThat(label).isEqualTo("引用已失效");
    }

    @Test
    void sharedCustodianCanSubmitButDisabledLocationBlocksRestoration() {
        var repairs = new AssetRepairPort(db, json, null, null);
        var asset = new AssetRepairPort.AssetState(1, "A", "设备", 1, "IN_USE", "SHARED",
                2L, 3L, null, 4L, null, 5L, "办公室", "ACTIVE", "NORMAL", null);
        doReturn(List.of(asset)).when(db).query(contains("FROM fams_asset a"),
                ArgumentMatchers.<RowMapper<?>>any(), eq(1L));
        var user = new RequisitionActorContext.Current(7, "user", 4, 3, Set.of(Role.EMPLOYEE));
        when(db.queryForObject(anyString(), eq(Long.class), org.mockito.Mockito.any(Object[].class))).thenReturn(0L);
        assertThatThrownBy(() -> repairs.submission(user, 1, 2)).hasMessage("REPAIR_ASSET_CHANGED");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(repairs, "requireActiveTarget", asset))
                .hasMessage("REPAIR_RETURN_TARGET_INACTIVE");
    }

    @Test
    void activeLocationCannotCompensateForMissingOrganizationOrInactiveCustodian() {
        var repairs = new AssetRepairPort(db, json, null, null);
        when(db.queryForObject(contains("FROM fams_location"), eq(Long.class), eq(5L))).thenReturn(1L);
        when(db.queryForObject(contains("FROM fams_employee"), eq(Long.class), eq(4L), eq(2L))).thenReturn(0L);
        for (Long organization : new Long[] {null, 2L}) {
            var asset = new AssetRepairPort.AssetState(1, "A", "设备", 1, "IN_USE", "PERSONAL",
                    organization, 3L, 4L, null, null, 5L, "办公室", "ACTIVE", "NORMAL", null);
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(repairs, "requireActiveTarget", asset))
                    .hasMessage("REPAIR_RETURN_TARGET_INACTIVE");
        }
        verify(db).queryForObject(contains("FROM fams_employee"), eq(Long.class), eq(4L), eq(2L));
    }
}
