package com.fams.persistence;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

/** Retains each persisted fingerprint format, including separators and null handling. */
public final class StoredFingerprint {
    private StoredFingerprint() { }

    public static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public static String hash(String value) {
        return hash(value.getBytes(StandardCharsets.UTF_8));
    }

    public static String reassignment(ObjectMapper json, long id, long version, Object input) {
        return hash(id + ":" + version + ":" + json.writeValueAsString(input));
    }

    public static String fingerprintV1(ObjectMapper json, String operation, long version, Object body) {
        String canonical = json.writeValueAsString(canonical(json, json.valueToTree(body)));
        return hash("F1\n" + operation + "\n" + version + "\n" + canonical);
    }

    private static JsonNode canonical(ObjectMapper json, JsonNode value) {
        if (value.isObject()) {
            var result = json.createObjectNode();
            value.properties().stream()
                    .filter(entry -> !entry.getValue().isNull())
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> result.set(entry.getKey(), canonical(json, entry.getValue())));
            return result;
        }
        if (value.isArray()) {
            var result = json.createArrayNode();
            value.forEach(item -> result.add(canonical(json, item)));
            return result;
        }
        return value;
    }
}
