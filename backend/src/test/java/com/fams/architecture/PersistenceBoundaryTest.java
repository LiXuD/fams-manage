package com.fams.architecture;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Keeps the migrated JDBC and MyBatis boundaries on named application types. */
class PersistenceBoundaryTest {
    private static final List<String> TYPED_BOUNDARIES = List.of(
            "asset.AssetMapper", "asset.AssetRepository", "asset.AssetScrapPort",
            "asset.AssetLedgerExportService",
            "asset.AssetLossPort", "asset.AssetLossRepository", "asset.AssetRepairPort",
            "asset.AssetHandoverPort", "asset.AssetInventoryReadPort", "asset.AssetInventorySealPort",
            "asset.AssetReturnPort", "asset.AssetTransferPort",
            "asset.AssetFactoryRepairPort", "asset.AssetFactoryReplacementPort",
            "assetimport.AssetImportExecutionRepository", "assetimport.AssetImportIntakeRepository",
            "auth.AccountAdminMapper", "auth.AccountAdminRepository", "auth.AuthAccountMapper", "auth.MyBatisAuthAccountStore",
            "auth.InventoryExecutorPort", "auth.RequisitionActorContext", "auth.OperationLogAccess",
            "masterdata.RequisitionMasterDataPort",
            "masterdata.AssetCategoryMapper", "masterdata.AssetCategoryRepository",
            "masterdata.BrandMapper", "masterdata.BrandRepository",
            "masterdata.IdentityMasterDataMapper", "masterdata.IdentityMasterDataRepository",
            "masterdata.LocationMapper", "masterdata.LocationRepository",
            "masterdata.WarehouseMapper", "masterdata.WarehouseRepository",
            "scrap.ScrapReadRepository", "scrap.ScrapFollowUpRepository", "scrap.ScrapReviewRepository",
            "scrap.ScrapInitialRepository", "repair.RepairReadRepository", "repair.RepairCollaborationRepository",
            "repair.RepairFactoryScopeRepository", "repair.RepairFactoryRoundRepository", "repair.RepairFactoryFactsRepository",
            "repair.RepairFactoryReplacementRepository", "repair.RepairFactoryHeaderRepository",
            "repair.LossRepairPort",
            "loss.LossReadRepository", "transfer.TransferReadRepository",
            "targetchange.TargetChangeRepository", "targetchange.TargetChangePort", "inbound.InboundReassignmentRepository",
            "inbound.InboundTransitionRepository", "inbound.InboundAttachmentPort", "inbound.InboundService",
            "attachment.AttachmentEvidencePort", "attachment.AttachmentRegistry", "repair.InventoryRepairPort",
            "attachment.AttachmentReadService", "attachment.AttachmentUploadKeys", "attachment.AttachmentCleanupService",
            "attachment.AttachmentObjectGuard", "attachment.AttachmentReconciliationService",
            "business.BorrowRequestDatePort", "loan.LoanReceiptPort", "loan.LoanRepository",
            "loan.AssetReturnRepository", "loan.AssetReturnReassignmentService",
            "loan.LoanReminderService", "loan.LoanReturnRepairPort",
            "loan.LoanLossPort", "loan.LoanRepairPort", "loan.LoanInitialPort",
            "repair.RepairInitialPort", "repair.RepairInitialRepository",
            "job.DurableJobRepository", "requisition.RequisitionReassignmentRepository",
            "requisition.ProxyConfirmationRepository", "requisition.ProxyConfirmationAttachmentPort",
            "requisition.RequisitionHandoverRepository", "requisition.RequisitionWorkflowRepository",
            "requisition.RequisitionReadRepository", "requisition.BusinessResultNoticeRepository",
            "requisition.RequisitionBorrowDatePort", "reminder.DutyRepository", "reminder.MessageReadRepository",
            "reminder.ReminderScanRepository",
            "inventory.InventoryTaskRepository", "inventory.InventoryObservationRepository", "inventory.InventoryNormalReviewRepository",
            "inventory.InventorySelectionRepository", "inventory.InventoryReadinessRepository",
            "inventory.InventorySynchronizationRepository", "inventory.InventoryFindingRepository",
            "inventory.InventorySealRepository", "inventory.InventorySealSourceRepository",
            "inventory.InventoryLateEvidencePort", "inventory.InventoryLateEvidencePort$Task",
            "inventory.InventoryLateRepository", "inventory.InventoryLateRegistrationRepository",
            "inventory.InventoryAssetUse", "inventory.InventoryAttachmentPort", "inventory.InventoryPhotoReadService",
            "inventory.InventoryRepairPhotoReadService", "inventory.InventoryUploadRetention");

    private static final Map<String, List<String>> XML_STATEMENTS = Map.of(
            "asset.AssetMapper", List.of("find", "lock", "list", "count", "insert", "insertInitial", "update",
                    "referenceViews", "replay", "savedFilters", "savedFilter", "tag", "timeline", "printJob", "printItems"),
            "auth.AccountAdminMapper", List.of("listAccounts", "findAccount", "findCurrentAuthorization",
                    "findScopes", "findOrganizationReferences", "findWarehouseReferences",
                    "findActiveAuthorizations"),
            "auth.AuthAccountMapper", List.of("findByNormalizedUsername", "findById"),
            "masterdata.AssetCategoryMapper", List.of("find", "findForUpdate", "findByCode", "list", "listActive"),
            "masterdata.BrandMapper", List.of("find", "findByCode", "list", "listActive"),
            "masterdata.IdentityMasterDataMapper", List.of("listOrganizations", "findOrganization",
                    "findOrganizationByCode", "listEmployees", "findEmployee", "findEmployeeByNumber",
                    "countActiveAuthorizationScopes", "countOrganizationCycle"),
            "masterdata.LocationMapper", List.of("find", "findForUpdate", "findByCode", "list", "listActive",
                    "countActive", "findOpenInboundReferenceIdForUpdate"),
            "masterdata.WarehouseMapper", List.of("findOpenInboundReferenceIdForUpdate"));

    @Test
    void migratedPersistenceBoundariesUseNamedParametersAndResults() throws ClassNotFoundException {
        for (String boundary : TYPED_BOUNDARIES) {
            for (var method : Class.forName("com.fams." + boundary).getDeclaredMethods()) {
                if (method.isSynthetic()) {
                    continue;
                }
                assertTrue(!containsMap(method.getGenericReturnType())
                                && Arrays.stream(method.getGenericParameterTypes()).noneMatch(PersistenceBoundaryTest::containsMap),
                        () -> "Use a named persistence type for " + method.toGenericString());
            }
        }
    }

    @Test
    void migratedMyBatisStatementsLoadFromXml() throws ClassNotFoundException {
        var configuration = new Configuration();
        for (var entry : XML_STATEMENTS.entrySet()) {
            String mapperName = "com.fams." + entry.getKey();
            configuration.addMapper(Class.forName(mapperName));
            for (String methodName : entry.getValue()) {
                String statementId = mapperName + "." + methodName;
                var statement = configuration.getMappedStatement(statementId);
                assertTrue(statement.getResource().endsWith(mapperName.replace('.', '/') + ".xml"),
                        () -> statementId + " should load from its Mapper XML, got " + statement.getResource());
            }
        }
    }

    private static boolean containsMap(Type type) {
        if (type instanceof Class<?> raw) {
            return Map.class.isAssignableFrom(raw) || raw.isArray() && containsMap(raw.getComponentType());
        }
        if (type instanceof ParameterizedType parameterized) {
            return containsMap(parameterized.getRawType())
                    || Arrays.stream(parameterized.getActualTypeArguments()).anyMatch(PersistenceBoundaryTest::containsMap);
        }
        return false;
    }
}
