package com.fams.asset;

import java.time.LocalDateTime;

record AssetSavedFilterRow(long id, long ownerId, String name, String criteriaJson, long version,
        LocalDateTime createdAt, LocalDateTime updatedAt) {}
