package com.fams.asset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

class FrozenCustodyTest {
    private final ObjectMapper json = new ObjectMapper();

    @ParameterizedTest
    @ValueSource(strings = {"lifecycle", "custodyType", "usingOrganizationId", "responsibleEmployeeId",
            "departmentResponsibleEmployeeId", "warehouseId", "locationId"})
    void changedLossCustodyCannotBeReused(String field) {
        var row = new AssetLossRepository.AssetState(1, "A", "设备", 1, "IN_USE", "PERSONAL",
                2L, 3L, null, null, 4L, "ACTIVE", "LOST", null, null);
        var source = snapshot();
        assertThat(matches(row, source)).isTrue();
        source.put(field, "99");
        assertThat(matches(row, source)).isFalse();
    }

    private boolean matches(AssetLossRepository.AssetState row, ObjectNode source) {
        return Boolean.TRUE.equals(ReflectionTestUtils.invokeMethod(AssetLossPort.class, "matchesCustody", row, source));
    }

    @ParameterizedTest
    @ValueSource(strings = {"usingOrganizationId", "responsibleEmployeeId", "departmentResponsibleEmployeeId",
            "warehouseId", "locationId"})
    void repairReturnRejectsAnyChangedOriginalCustodyId(String field) {
        var row = new AssetRepairPort.AssetState(1, "A", "设备", 1, "UNDER_REPAIR", "PERSONAL",
                2L, 2L, 3L, null, null, 4L, "位置", "ACTIVE", "NORMAL", null);
        var source = snapshot().put(field, 99L);
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(AssetRepairPort.class,
                "requireOriginalCustody", row, source))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage("REPAIR_RETURN_TARGET_CHANGED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"employeeVersion", "organizationVersion", "locationVersion", "receiverAccountId"})
    void approvedRepairTargetRequiresFrozenVersionsAndConsistentReceiver(String field) {
        var target = new AssetRepairPort.ReturnTarget("PERSONAL", "3", "人员", 1, "2", "部门", 2, "4", "位置", 3, "5");
        ObjectNode input = json.valueToTree(target);
        input.put(field, 99);
        reject(input, target);
        if (!field.equals("receiverAccountId")) {
            input.remove(field);
            reject(input, target);
        }
    }

    private void reject(ObjectNode input, AssetRepairPort.ReturnTarget target) {
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(AssetRepairPort.class,
                "requireTargetVersions", input, target))
                .isInstanceOf(AssetHandoverPort.Failure.class).hasMessage("REPAIR_RETURN_TARGET_CHANGED");
    }

    private ObjectNode snapshot() {
        return json.createObjectNode().put("lifecycle", "IN_USE").put("custodyType", "PERSONAL")
                .put("usingOrganizationId", "2").put("responsibleEmployeeId", "3").put("locationId", "4");
    }
}
