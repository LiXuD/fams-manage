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
            "asset.AssetMapper", "asset.AssetRepository",
            "auth.AccountAdminMapper", "auth.AccountAdminRepository",
            "masterdata.IdentityMasterDataMapper", "masterdata.IdentityMasterDataRepository",
            "masterdata.LocationMapper", "masterdata.LocationRepository",
            "scrap.ScrapReadRepository", "scrap.ScrapFollowUpRepository", "scrap.ScrapReviewRepository",
            "scrap.ScrapInitialRepository", "repair.RepairReadRepository", "repair.RepairCollaborationRepository",
            "repair.RepairFactoryScopeRepository", "repair.RepairFactoryRoundRepository", "repair.RepairFactoryFactsRepository",
            "repair.RepairFactoryReplacementRepository", "repair.RepairFactoryHeaderRepository",
            "loss.LossReadRepository", "transfer.TransferReadRepository",
            "inventory.InventoryTaskRepository", "inventory.InventoryObservationRepository", "inventory.InventoryNormalReviewRepository",
            "inventory.InventorySelectionRepository", "inventory.InventoryReadinessRepository",
            "inventory.InventorySynchronizationRepository", "inventory.InventoryFindingRepository",
            "inventory.InventorySealRepository", "inventory.InventorySealSourceRepository",
            "inventory.InventoryLateRepository", "inventory.InventoryLateRegistrationRepository");

    private static final Map<String, List<String>> XML_STATEMENTS = Map.of(
            "asset.AssetMapper", List.of("find", "lock", "list", "count", "insert", "insertInitial", "update",
                    "referenceViews", "replay", "savedFilters", "savedFilter", "tag", "timeline", "printJob", "printItems"),
            "auth.AccountAdminMapper", List.of("listAccounts", "findAccount", "findCurrentAuthorization",
                    "findScopes", "findOrganizationReferences", "findWarehouseReferences",
                    "findActiveAuthorizations"),
            "masterdata.IdentityMasterDataMapper", List.of("listOrganizations", "findOrganization",
                    "findOrganizationByCode", "listEmployees", "findEmployee", "findEmployeeByNumber"),
            "masterdata.LocationMapper", List.of("find", "findForUpdate", "findByCode", "list", "listActive",
                    "countActive", "findOpenInboundReferenceIdForUpdate"));

    @Test
    void migratedPersistenceBoundariesUseNamedParametersAndResults() throws ClassNotFoundException {
        for (String boundary : TYPED_BOUNDARIES) {
            for (var method : Class.forName("com.fams." + boundary).getDeclaredMethods()) {
                if (method.isSynthetic() || allowedMap(boundary, method.getName())) {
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

    private static boolean allowedMap(String boundary, String method) {
        // The original packet serializer preserves the sealed JSON field order and explicit null values.
        return boundary.equals("inventory.InventorySealSourceRepository")
                && (method.equals("selectionHistory") || method.equals("evidenceRows"));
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
