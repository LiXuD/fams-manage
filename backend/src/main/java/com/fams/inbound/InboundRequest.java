package com.fams.inbound;

import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Preserves the historical fingerprint while exposing each command's named fields. */
record InboundRequest(String fingerprintJson, JsonNode fields) {

    static InboundRequest from(Map<String, Object> body, ObjectMapper json) {
        String payload = json.writeValueAsString(body);
        return new InboundRequest(payload, json.readTree(payload));
    }

    Cancellation cancellation() {
        return new Cancellation(fingerprintJson, fields.get("reason"));
    }

    Decision decision() {
        return new Decision(fingerprintJson, fields.get("decision"), fields.get("reason"), fields.get("comment"));
    }

    Acceptance acceptance() {
        return new Acceptance(fingerprintJson, fields.get("assetVersion"), fields.get("lockVersion"),
                fields.get("observedAssetCode"), fields.get("notes"));
    }

    record Cancellation(String fingerprintJson, JsonNode reasonValue) {
        String reason() {
            return requiredText(reasonValue, 500, "INBOUND_CANCEL_REASON_REQUIRED");
        }
    }

    record Decision(String fingerprintJson, JsonNode outcomeValue, JsonNode reasonValue, JsonNode commentValue) {
        String outcome() {
            return requiredText(outcomeValue, 20, "INBOUND_DECISION_INVALID");
        }

        String comment(String outcome) {
            return "REJECTED".equals(outcome)
                    ? requiredText(reasonValue, 1000, "INBOUND_DECISION_REASON_REQUIRED")
                    : optionalText(commentValue, 1000);
        }
    }

    record Acceptance(String fingerprintJson, JsonNode assetVersionValue, JsonNode lockVersionValue,
            JsonNode observedAssetCodeValue, JsonNode notesValue) {
        long assetVersion() {
            return nonnegativeLong(assetVersionValue);
        }

        long lockVersion() {
            return nonnegativeLong(lockVersionValue);
        }

        String observedAssetCode() {
            return requiredText(observedAssetCodeValue, 128, "INBOUND_OBSERVED_ASSET_CODE_MISMATCH");
        }

        String notes() {
            return optionalText(notesValue, 1000);
        }
    }

    static long nonnegativeLong(JsonNode value) {
        if (value != null && (value.isTextual() || value.isIntegralNumber())) {
            try {
                long result = Long.parseLong(value.asText());
                if (result >= 0) {
                    return result;
                }
            } catch (NumberFormatException ignored) {
                // Values outside the signed 64-bit range are invalid references.
            }
        }
        throw InboundFailure.invalid("INBOUND_REFERENCE_INVALID");
    }

    private static String requiredText(JsonNode value, int max, String code) {
        if (value == null || !value.isTextual() || value.asText().isBlank() || value.asText().strip().length() > max) {
            throw InboundFailure.invalid(code);
        }
        return value.asText().strip();
    }

    static String optionalText(JsonNode value, int max) {
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual() || value.asText().length() > max) {
            throw InboundFailure.invalid("INBOUND_FIELD_INVALID");
        }
        return value.asText().strip();
    }
}
