package com.fams.masterdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

class ParameterSnapshotShapeTest {
    private final ObjectMapper json = new ObjectMapper();
    private final BusinessParameterService service = new BusinessParameterService(null, null, null, json, Clock.systemUTC());

    @Test
    void onlyAnImmediateObjectSnapshotIsAccepted() {
        reject(null);
        reject(json.readTree("[]"));
        reject(json.readTree("{}"));
        reject(json.readTree("{\"effectiveAt\":1}"));
        reject(json.readTree("{\"unexpected\":1}"));
        reject(json.readTree("{\"snapshot\":null}"));
        reject(json.readTree("{\"snapshot\":{}}"));
    }

    @Test
    void unknownMissingAndMalformedThresholdFieldsAreRejected() {
        var root = json.createObjectNode();
        var snapshot = root.putObject("snapshot");
        snapshot.put("timezone", "UTC").put("adminDecisionDeadlineWorkdays", 1)
                .put("warehouseClaimDeadlineWorkdays", 1).put("warehouseFirstExecutionDeadlineWorkdays", 1)
                .put("handoverAcceptanceDeadlineNaturalDays", 1);
        snapshot.putArray("workWeek").add(1);
        snapshot.putArray("holidays");
        snapshot.putArray("adjustedWorkdays");
        snapshot.put("notificationEscalationThresholds", false);
        reject(root);
        snapshot.put("extra", 1);
        reject(root);
        snapshot.remove("extra");
        ObjectNode thresholds = snapshot.putObject("notificationEscalationThresholds");
        reject(root);
        thresholds.put("administratorUnreadHours", 1).put("onDutyWarehouseOperatorUnreadHours", 1)
                .put("firstExecutionOverdueNaturalDays", 1).put("receiptDueUnreadHours", 1).put("unknown", 1);
        reject(root);
        thresholds.remove("unknown");
        thresholds.putObject("receiptDueUnreadHours");
        reject(root);
    }

    private void reject(JsonNode raw) {
        var failure = assertThrows(MasterDataOperationException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "parse", raw));
        assertThat(failure.code()).isEqualTo("MASTER_DATA_INVALID");
        assertThat(failure.status()).isEqualTo(400);
    }
}
