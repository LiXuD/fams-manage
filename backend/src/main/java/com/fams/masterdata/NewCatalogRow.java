package com.fams.masterdata;

import java.time.Instant;

/** MyBatis writes the generated id back to this per-insert object. Other values stay immutable. */
abstract class NewCatalogRow {
    private Long id;
    private final String code;
    private final String normalizedCode;
    private final String name;
    private final String description;
    private final long actorId;
    private final Instant now;

    NewCatalogRow(
            String code,
            String normalizedCode,
            String name,
            String description,
            long actorId,
            Instant now) {
        this.code = code;
        this.normalizedCode = normalizedCode;
        this.name = name;
        this.description = description;
        this.actorId = actorId;
        this.now = now;
    }

    Long getId() { return id; }
    void setId(Long id) { this.id = id; }
    String getCode() { return code; }
    String getNormalizedCode() { return normalizedCode; }
    String getName() { return name; }
    String getDescription() { return description; }
    long getActorId() { return actorId; }
    Instant getNow() { return now; }
}
