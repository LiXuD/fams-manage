package com.fams.asset;

import java.time.LocalDateTime;

record AssetTimelineRow(long id, String eventType, LocalDateTime occurredAt, String summaryJson,
        String businessType, long businessId) {}
