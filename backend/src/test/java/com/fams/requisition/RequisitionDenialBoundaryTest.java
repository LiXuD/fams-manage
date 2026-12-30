package com.fams.requisition;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetHandoverPort;
import com.fams.proxy.ProxyReceiptFailure;
import com.fams.proxy.ProxyReceiptPort;
import com.fams.proxy.ProxyViews;
import com.fams.targetchange.TargetChangeFailure;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class RequisitionDenialBoundaryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ObjectMapper json = new ObjectMapper();
    private final RequisitionProxyConfirmationService confirmations = new RequisitionProxyConfirmationService(
            db, null, null, List.of(), json, Clock.systemUTC(), null);

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void errorAdaptersPreserveStatusAndCorrelation(boolean supplied) {
        var request = new MockHttpServletRequest();
        var id = UUID.randomUUID();
        if (supplied) {
            request.setAttribute("fams.request.id", id);
        }
        int status = supplied ? 409 : 503;
        var responses = List.of(new HandoverErrorHandler().failure(new AssetHandoverPort.Failure("FAILED", status), request),
                new TargetChangeCompatibilityErrorHandler().failure(new TargetChangeFailure("FAILED", status), request),
                new RequisitionErrorHandler().proxyFailure(new ProxyReceiptFailure(status, "FAILED"), request));
        for (var response : responses) {
            assertThat(response.getStatusCode().value()).isEqualTo(status);
            assertThat(response.getBody().getRequestId()).isNotNull();
            if (supplied) {
                assertThat(response.getBody().getRequestId()).isEqualTo(id);
            }
        }
    }

    @Test
    void nonTupleAndNonStringKeysCannotEnterLegacyMatching() {
        for (Object value : List.of("value", Map.of("id", 2), Map.of(1, 2, "id", 3))) {
            assertThat(ProxyReceiptPayloads.matches(json, value, "different")).isFalse();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void lockedWorkflowFactsReflectRowPresence(boolean present) {
        when(db.queryForList(anyString(), eq(Long.class), any(Object[].class)))
                .thenReturn(present ? List.of(1L) : List.of());
        var workflow = new RequisitionWorkflowRepository(db);
        assertThat(workflow.hasActiveOwnership(2)).isEqualTo(present);
        assertThat(workflow.hasPendingChange(2)).isEqualTo(present);
        assertThat(workflow.hasApprovedDecision(2, 3)).isEqualTo(present);
        assertThat(new RequisitionHandoverRepository(db).hasApprovedDecision(2, 3)).isEqualTo(present);
    }

    @Test
    void proxyNeedsHeaderAndOneCurrentOwner() {
        var port = new RequisitionProxyReceiptPort(db, null);
        assertThatThrownBy(() -> port.requireProcessor(1, 2)).hasMessage("REQUISITION_UNAVAILABLE");
        when(db.queryForList(contains("SELECT id FROM fams_requisition"), eq(Long.class), eq(2L)))
                .thenReturn(List.of(2L));
        assertThatThrownBy(() -> port.requireProcessor(1, 2)).hasMessage("PROXY_RECEIPT_NOT_PROCESSOR");
        when(db.queryForList(contains("SELECT processor_account_id"), eq(Long.class), eq(2L)))
                .thenReturn(List.of(3L)).thenReturn(List.of(1L));
        assertThatThrownBy(() -> port.requireProcessor(1, 2)).hasMessage("PROXY_RECEIPT_NOT_PROCESSOR");
        port.requireProcessor(1, 2);
    }

    @Test
    void unknownProxyDomainCannotResolveAttachmentOrSubmission() {
        var port = new ProxyConfirmationAttachmentPort(db, null, List.of());
        var row = mock(ProxyConfirmationRepository.AttachmentState.class);
        when(row.businessType()).thenReturn("OTHER");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(port, "business", row))
                .hasMessage("REQUISITION_UNAVAILABLE");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(confirmations, "business", "OTHER"))
                .hasMessage("PROXY_RECEIPT_BUSINESS_TYPE_INVALID");
    }

    @Test
    void staleDraftOrAdvancedStateBlocksSubmission() {
        var row = mock(ProxyViews.ConfirmationRow.class);
        when(row.confirmationStatus()).thenReturn("SUBMITTED");
        for (long version : List.of(0L, 1L)) {
            assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(confirmations, "state", row, version, "DRAFT"))
                    .hasMessage("PROXY_RECEIPT_VERSION_CONFLICT");
        }
        for (String reason : new String[] {null, "", "  "}) {
            Boolean blank = ReflectionTestUtils.invokeMethod(confirmations, "blank", reason);
            assertThat(blank).isTrue();
        }
    }

    @Test
    void legacyReceiptTimestampsAndOptionalSignerRetainMeaning() {
        var row = mock(ProxyViews.ConfirmationRow.class);
        when(row.actualReceivedAt()).thenReturn(Timestamp.from(Instant.EPOCH),
                LocalDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC));
        for (String metadata : List.of("{}", "{\"actualSignerEmployeeId\":null}", "{\"actualSignerEmployeeId\":7}")) {
            when(row.evidenceMetadataJson()).thenReturn(metadata);
            ProxyReceiptPort.ExecutionEvidence value = ReflectionTestUtils.invokeMethod(
                    confirmations, "executionEvidence", row);
            assertThat(value.actualReceivedAt()).isEqualTo(Instant.EPOCH);
            assertThat(value.actualSignerEmployeeId()).isEqualTo(metadata.contains("7") ? 7L : null);
        }
    }
}
