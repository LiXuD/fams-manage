package com.fams.asset;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** URL filters in request order. Business validation runs inside the calling service transaction. */
record AssetSearchRequest(List<Criterion> criteria) {
    AssetSearchRequest {
        criteria = List.copyOf(criteria);
    }

    static AssetSearchRequest fromParameters(Map<String, String> parameters) {
        var criteria = parameters.entrySet().stream()
                .filter(entry -> entry.getValue() != null && !entry.getValue().isBlank())
                .filter(entry -> !"page".equals(entry.getKey()) && !"pageSize".equals(entry.getKey()))
                .map(entry -> new Criterion(Field.fromParameter(entry.getKey()), entry.getValue()))
                .toList();
        return new AssetSearchRequest(criteria);
    }

    record Criterion(Field field, String value) {}

    enum Field {
        ASSET_CODE("assetCode"),
        NAME("name"),
        SERIAL_NUMBER("serialNumber"),
        ASSET_CATEGORY("assetCategoryId"),
        WAREHOUSE("warehouseId"),
        LOCATION("locationId"),
        ORGANIZATION("organizationId"),
        USING_ORGANIZATION("usingOrganizationId"),
        RESPONSIBLE_EMPLOYEE("responsibleEmployeeId"),
        DEPARTMENT_RESPONSIBLE_EMPLOYEE("departmentResponsibleEmployeeId"),
        LIFECYCLE("lifecycle"),
        EXCEPTION("exception"),
        USAGE_MODE("usageMode"),
        INBOUND_FROM("inboundDateFrom"),
        INBOUND_TO("inboundDateTo"),
        LAST_INVENTORY_FROM("lastInventoryDateFrom"),
        LAST_INVENTORY_TO("lastInventoryDateTo"),
        INVENTORY_BEFORE("inventoryBefore"),
        BORROW_OVERDUE("borrowOverdue"),
        CURRENT_PROCESSOR("currentProcessorId"),
        BUSINESS_REFERENCE("businessReference"),
        LONG_UNINVENTORIED("longUninventoried"),
        UNKNOWN("");

        private static final Map<String, Field> BY_PARAMETER = Arrays.stream(values())
                .filter(field -> field != UNKNOWN)
                .collect(Collectors.toUnmodifiableMap(Field::parameter, field -> field));

        private final String parameter;

        Field(String parameter) {
            this.parameter = parameter;
        }

        String parameter() {
            return parameter;
        }

        static Field fromParameter(String parameter) {
            return BY_PARAMETER.getOrDefault(parameter, UNKNOWN);
        }
    }
}
