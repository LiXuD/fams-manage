package com.fams.repair;

import com.fams.persistence.StoredFingerprint;

import tools.jackson.databind.ObjectMapper;

/** F1 sorts object members, preserves array order and normalizes absent optional fields. */
public final class RepairFactoryPayloads {
    private RepairFactoryPayloads() {}

    public static String fingerprint(
            ObjectMapper json, String operation, long version, Object body) {
        return StoredFingerprint.fingerprintV1(json, operation, version, body);
    }
}
