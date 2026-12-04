package com.fams.report;

import java.time.LocalDateTime;

record WorkbenchApprovalRow(String businessType, String businessId, String parentId, String reference,
                            String status, LocalDateTime changedAt) {}
