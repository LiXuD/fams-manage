package com.fams.business;

import java.util.HashMap;
import java.util.List;

/** The caller locks and authorizes its own workflow before comparing all submitted item versions. */
public record ReassignmentSnapshot(String id, long version, String status, long assetVersion, long lockVersion) {
    public static boolean matches(List<ReassignmentSnapshot> current, List<ReassignmentSnapshot> submitted) {
        if (current.size() != submitted.size()) {
            return false;
        }
        var byId = new HashMap<String, ReassignmentSnapshot>();
        for (var row : submitted) {
            if (byId.putIfAbsent(row.id(), row) != null) {
                return false;
            }
        }
        for (var row : current) {
            if (!row.equals(byId.remove(row.id()))) {
                return false;
            }
        }
        return true;
    }
}
