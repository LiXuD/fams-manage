package com.fams.inbound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class InboundInputContractTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void missingAndMalformedVersionValuesCannotDefaultToZero() {
        assertThrows(InboundFailure.class, () -> InboundRequest.nonnegativeLong(null));
        for (String raw : List.of("null", "-1", "0.5", "true", "\"invalid\"", "\"9223372036854775808\"")) {
            JsonNode value = json.readTree(raw);
            var failure = assertThrows(InboundFailure.class, () -> InboundRequest.nonnegativeLong(value));
            assertThat(failure.code()).isEqualTo("INBOUND_REFERENCE_INVALID");
        }
        assertThat(InboundRequest.nonnegativeLong(json.readTree("\"0\""))).isZero();
    }

    @Test
    void notesCannotBeCoercedAndObservedCodeIsRequired() {
        assertThrows(InboundFailure.class, () -> InboundRequest.optionalText(json.valueToTree(false), 1));
        assertThrows(InboundFailure.class, () -> InboundRequest.optionalText(json.valueToTree("ab"), 1));
        for (JsonNode value : new JsonNode[] {null, json.nullNode(), json.valueToTree(" "), json.valueToTree("a".repeat(129))}) {
            var request = new InboundRequest.Acceptance("{}", null, null, value, null);
            assertThat(assertThrows(InboundFailure.class, request::observedAssetCode).code())
                    .isEqualTo("INBOUND_OBSERVED_ASSET_CODE_MISMATCH");
        }
    }

    @Test
    void changingADefaultStillRequiresExplicitItems() {
        for (String field : List.of("defaultTargetWarehouse", "defaultTargetLocation")) {
            var input = InboundDraftRequest.from(Map.of(field, Map.of()), json);
            assertThat(input.replacesItems()).isTrue();
            assertThat(assertThrows(InboundFailure.class, input::lines).code()).isEqualTo("INBOUND_ITEMS_INVALID");
        }
        for (Object invalid : List.of("item", List.of(), Collections.nCopies(501, Map.of()))) {
            var input = InboundDraftRequest.from(Map.of("items", invalid), json);
            assertThat(assertThrows(InboundFailure.class, input::lines).code()).isEqualTo("INBOUND_ITEMS_INVALID");
        }
        var wrong = InboundDraftRequest.from(Map.of("items", List.of("bad")), json);
        assertThat(assertThrows(InboundFailure.class, wrong::lines).code()).isEqualTo("INBOUND_REQUEST_INVALID");
        var noReference = InboundDraftRequest.from(Map.of("items", List.of(Map.of("asset", "bad"))), json);
        assertThrows(InboundFailure.class, () -> noReference.lines().getFirst().asset());
    }
}
