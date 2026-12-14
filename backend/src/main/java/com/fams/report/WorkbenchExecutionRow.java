package com.fams.report;

import java.time.LocalDateTime;

record WorkbenchExecutionRow(String businessType, String businessId, String parentId, String reference,
                             String status, String stage, String action, String processorAccountId,
                             String processorName, LocalDateTime changedAt) {}
