package com.fams.repair;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fams.asset.AssetRepairPort;
import com.fams.attachment.AttachmentGrantSigner;
import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import com.fams.business.InitialRepairPort;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

class RepairReadBoundaryTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final RequisitionActorContext.Actor actor = mock(RequisitionActorContext.Actor.class);
    private final ObjectMapper json = new ObjectMapper();

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void existenceQueriesDistinguishAbsentFacts(boolean found) {
        when(db.queryForList(anyString(), eq(Long.class), any(Object[].class))).thenReturn(found ? List.of(1L) : List.of());
        when(db.queryForList(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(found ? List.of(1) : List.of());
        when(db.queryForList(anyString(), eq(String.class), any(Object[].class))).thenReturn(found ? List.of("7") : List.of());
        var invitations = new RepairCollaborationRepository(db);
        assertThat(invitations.hasActiveInvitation(1, 2)).isEqualTo(found);
        assertThat(invitations.lockEligibleTechnician(2)).isEqualTo(found);
        assertThat(new RepairFactoryReplacementRepository(db).lockDestroyedOriginal(1, 2)).isEqualTo(found);
        assertThat(new RepairInitialRepository(db).hasChangedRound(1)).isEqualTo(found);
        assertThat(new RepairReadRepository(db).latestLossReportId(1)).isEqualTo(found ? "7" : null);
    }

    @Test
    void inventoryLinksRequireSameAssetAndOpenRepair() {
        var service = mock(RepairService.class);
        var detail = mock(RepairViews.RepairDetail.class);
        when(service.getDetail(actor, 1)).thenReturn(detail);
        when(detail.assetId()).thenReturn("2");
        when(detail.status()).thenReturn("CLOSED");
        var port = new InventoryRepairPort(service, db, json, Clock.systemUTC());
        for (long asset : List.of(2L, 3L)) {
            assertThatThrownBy(() -> port.link(actor, 1, asset, 0, null)).hasMessage("INVENTORY_REPAIR_LINK_CHANGED");
        }
        assertThatThrownBy(() -> port.progress(actor, 1, 3)).hasMessage("INVENTORY_REPAIR_LINK_CHANGED");
        assertThatThrownBy(() -> port.evidence(actor, 1, 4)).hasMessage("INVENTORY_REPAIR_EVIDENCE_NOT_FOUND");
    }

    @Test
    void lockFailureRetriesExactlyOnceAndPropagatesSecondFailure() {
        var controller = new RepairController(null, null);
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        java.util.function.Supplier<String> action = () -> {
            throw new CannotAcquireLockException("attempt-" + attempts.incrementAndGet());
        };
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(controller, "retry", action))
                .isInstanceOf(CannotAcquireLockException.class).hasMessage("attempt-2");
    }

    @Test
    void grantKeepsClientPrefixAndRejectsUnknownEvidenceKind() {
        var photos = mock(RepairPhotoService.class);
        var actors = mock(RequisitionActorContext.class);
        when(actors.capture()).thenReturn(actor);
        var id = UUID.randomUUID();
        when(photos.grant(actor, 1, id)).thenReturn(new AttachmentGrantSigner.Grant("fixture", 60));
        for (String prefix : List.of("/api/v1", "/api/v1/mini")) {
            var grant = new RepairPhotoController(photos, actors).grant(1, id, new MockHttpServletRequest("POST",
                    prefix + "/repairs/1/photos/" + id + "/grant"));
            assertThat(grant.url()).startsWith(prefix + "/repairs/1/photos/");
        }
        var collaboration = new RepairCollaborationPhotoService(null, null, null, null);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(collaboration, "scope", actor, 1L, id, "invalid"))
                .hasMessage("REPAIR_EVIDENCE_NOT_FOUND");
    }

    @Test
    void emptyFactoryBodyPreservesVaryAndUnknownFileTimeIsUnchanged() {
        var response = mock(ServerHttpResponse.class);
        var headers = new HttpHeaders();
        when(response.getHeaders()).thenReturn(headers);
        var advice = new FactoryResponseAdvice(json);
        assertThat(advice.beforeBodyWrite(null, null, MediaType.APPLICATION_JSON, null, null, response)).isNull();
        assertThat(headers.getVary()).contains("Accept");
        Object legacy = ReflectionTestUtils.invokeMethod(RepairFactoryService.class, "fileTime", "legacy");
        assertThat(legacy).isEqualTo("legacy");
        assertThatThrownBy(() -> RepairFactoryCostPolicy.parse("LIMITED", null))
                .hasMessage("REPAIR_FACTORY_COST_POLICY_INVALID");
        assertThatThrownBy(() -> RepairFactoryCostPolicy.parse("LIMITED", "0"))
                .hasMessage("REPAIR_FACTORY_COST_POLICY_INVALID");
    }

    @Test
    void missingMultipartFilenameUsesFallback() throws Exception {
        var actors = mock(RequisitionActorContext.class);
        var beans = new StaticListableBeanFactory();
        var files = mock(RepairFactoryEvidenceService.class);
        beans.addBean("files", files);
        var controller = new RepairFactoryEvidenceController(actors, beans.getBeanProvider(RepairFactoryEvidenceService.class));
        var file = mock(MultipartFile.class);
        var key = UUID.randomUUID();
        var stream = java.io.InputStream.nullInputStream();
        when(file.getInputStream()).thenReturn(stream);
        controller.upload(1, 2, 3, key, 4, 5, 6, 7, "FAULT", null, null, file);
        verify(files).upload(null, 1, 2, 3, 4, 5, 6, 7, key, "FAULT", "evidence", null, stream);
    }

    @Test
    void dispatchSummaryDoesNotRequireAnApprovalChip() {
        var facts = mock(RepairFactoryFactsRepository.class);
        var round = mock(RepairFactoryFactsRepository.SummaryRound.class);
        when(round.expectedReturnDate()).thenReturn(LocalDate.of(2026, 1, 1));
        when(facts.latestRoundSummary(1)).thenReturn(round);
        when(db.queryForObject(anyString(), eq(Long.class), eq(1L))).thenReturn(1L);
        var guard = new RepairFactoryGuard(db, facts, mock(RepairFactoryScopeRepository.class),
                mock(RepairFactoryRoundRepository.class), null);
        var summary = guard.summary(1);
        assertThat(summary.scope()).isNull();
        assertThat(summary.round()).isNotNull();
    }

    @Test
    void initialDispositionAlsoPreventsReusingDestroyedOriginal() {
        when(db.queryForList(contains("FROM fams_initial_factory_disposition"), eq(Long.class), eq(1L), eq(2L)))
                .thenReturn(List.of(3L));
        assertThat(new RepairFactoryReplacementRepository(db).lockDestroyedOriginal(1, 2)).isTrue();
    }

    @Test
    void pendingCreatorMayCancelWithoutApprovalRole() {
        var row = mock(RepairReadRows.Header.class);
        when(row.creatorAccountId()).thenReturn(1L);
        when(row.repairStatus()).thenReturn("PENDING_ADMIN_DECISION");
        for (long id : List.of(1L, 2L)) {
            var user = new RequisitionActorContext.Current(id, "user", 4, 3, Set.of(Role.EMPLOYEE));
            var actions = new RepairDetailPolicy(user, row, null, null).actions(
                    new RepairDetailPolicy.Handling(false, false, false),
                    new RepairDetailPolicy.ReturnAccess(false, false), true, null);
            assertThat(actions.cancel()).isEqualTo(id == 1);
            assertThat(actions.approve()).isFalse();
        }
    }

    @ParameterizedTest
    @CsvSource({"NO_COST,FACTORY_NO_COST", "UNLIMITED,FACTORY_COST_ALLOWED"})
    void initialFactoryApprovalPreservesCostMode(String policy, String method) {
        var factory = new InitialRepairPort.Factory(1, "厂家", "联系人", "fixture", "地址", Instant.EPOCH,
                "凭证", LocalDate.EPOCH.plusDays(1), policy, null);
        var facts = new InitialRepairPort.Facts("FACTORY_REPAIR", "故障", "HIGH", Instant.EPOCH,
                Instant.EPOCH, 1L, "凭证", factory);
        var opening = new InitialRepairPort.Opening(2, null, facts, UUID.randomUUID(), 2, 3, "store", 4, "UTC", Instant.EPOCH);
        when(db.queryForObject("SELECT LAST_INSERT_ID()", Long.class)).thenReturn(7L);
        var port = new RepairInitialPort(db, null, json, null, null);
        ReflectionTestUtils.invokeMethod(port, "openFactory", opening, 1L, mock(AssetRepairPort.Snapshot.class), "{}");
        var writes = org.mockito.Mockito.mockingDetails(db).getInvocations().stream()
                .filter(call -> call.getArgument(0, String.class).contains("INSERT INTO fams_repair_factory_scope")).toList();
        assertThat(writes).hasSize(1);
        assertThat(writes.getFirst().getArguments()[2]).isEqualTo(method);
    }
}
