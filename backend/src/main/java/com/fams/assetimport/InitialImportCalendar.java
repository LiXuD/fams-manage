package com.fams.assetimport;

import com.fams.masterdata.BusinessCalendar;
import java.time.Instant;
import java.time.ZoneId;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** Default deadline for unresolved preflight rows, calculated in the frozen enterprise calendar. */
record InitialImportCalendar(ObjectNode snapshot, ZoneId zone) {
    static InitialImportCalendar read(ObjectMapper json, String stored) {
        var parsed = json.readTree(stored);
        var snapshot = parsed instanceof ObjectNode object ? object : json.createObjectNode();
        if (!snapshot.path("workWeek").isArray() || snapshot.path("workWeek").isEmpty()) {
            snapshot.putArray("workWeek").add("MONDAY").add("TUESDAY").add("WEDNESDAY").add("THURSDAY").add("FRIDAY");
        }
        String timezone = snapshot.path("timezone").asText("");
        if (timezone.isBlank()) {
            timezone = "Asia/Shanghai";
            snapshot.put("timezone", timezone);
        }
        return new InitialImportCalendar(snapshot, ZoneId.of(timezone));
    }

    Instant dueAt(Instant firstSeen) {
        return BusinessCalendar.workdayDeadline(snapshot, zone, firstSeen, 5);
    }
}
