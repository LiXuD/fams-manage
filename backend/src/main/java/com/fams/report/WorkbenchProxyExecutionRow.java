package com.fams.report;

import java.time.LocalDateTime;

record WorkbenchProxyExecutionRow(String confirmationId, String businessType, String businessId, String itemId,
                                  String assetCode, String status, String processorName,
                                  LocalDateTime recordedReceiptAt, LocalDateTime executedAt) {}
