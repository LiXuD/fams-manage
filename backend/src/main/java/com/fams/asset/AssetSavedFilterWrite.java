package com.fams.asset;

import java.time.Instant;

record AssetSavedFilterWrite(long ownerId, String name, String normalized, String criteriaJson, Instant now) {}
