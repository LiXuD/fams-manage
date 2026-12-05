package com.fams.report;

import java.time.LocalDateTime;

record WorkbenchScrapCorrectionRow(String correctionId, String scrapRequestId, String assetCode, String assetName,
                                   String targetCode, String targetName, String status, String processorName,
                                   LocalDateTime changedAt) {}
