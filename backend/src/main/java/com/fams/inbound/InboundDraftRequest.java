package com.fams.inbound;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Inbound draft fields with the original request serialization for idempotency. */
record InboundDraftRequest(
        String fingerprintJson,
        boolean empty,
        JsonNode businessDateValue,
        JsonNode notesValue,
        JsonNode itemValues,
        JsonNode defaultWarehouse,
        JsonNode defaultLocation) {

    static InboundDraftRequest from(Map<String, Object> body, ObjectMapper json) {
        var request = InboundRequest.from(body, json);
        var fields = request.fields();
        return new InboundDraftRequest(request.fingerprintJson(), body.isEmpty(), fields.get("businessDate"),
                fields.get("notes"), fields.get("items"), fields.get("defaultTargetWarehouse"),
                fields.get("defaultTargetLocation"));
    }

    boolean hasBusinessDate() {
        return businessDateValue != null;
    }

    LocalDate businessDate() {
        try {
            return LocalDate.parse(businessDateValue.asText());
        } catch (RuntimeException error) {
            throw InboundFailure.invalid("INBOUND_DATE_INVALID");
        }
    }

    boolean hasNotes() {
        return notesValue != null;
    }

    String notes() {
        return InboundRequest.optionalText(notesValue, 2000);
    }

    boolean replacesItems() {
        return itemValues != null || defaultWarehouse != null || defaultLocation != null;
    }

    List<Line> lines() {
        if (itemValues == null || !itemValues.isArray() || itemValues.isEmpty() || itemValues.size() > 500) {
            throw InboundFailure.invalid("INBOUND_ITEMS_INVALID");
        }
        return itemValues.valueStream().map(item -> {
            if (!item.isObject()) {
                throw InboundFailure.invalid("INBOUND_REQUEST_INVALID");
            }
            return new Line(item.get("asset"),
                    item.has("targetWarehouse") ? item.get("targetWarehouse") : defaultWarehouse,
                    item.has("targetLocation") ? item.get("targetLocation") : defaultLocation);
        }).toList();
    }

    record Line(JsonNode assetValue, JsonNode warehouseValue, JsonNode locationValue) {
        Reference asset() {
            return Reference.from(assetValue);
        }

        Reference warehouse() {
            return Reference.from(warehouseValue);
        }

        Reference location() {
            return Reference.from(locationValue);
        }
    }

    record Reference(JsonNode idValue, JsonNode versionValue) {
        private static Reference from(JsonNode value) {
            if (value == null || !value.isObject()) {
                throw InboundFailure.invalid("INBOUND_REQUEST_INVALID");
            }
            return new Reference(value.get("id"), value.get("version"));
        }

        long id() {
            return InboundRequest.nonnegativeLong(idValue);
        }

        long version() {
            return InboundRequest.nonnegativeLong(versionValue);
        }
    }
}
