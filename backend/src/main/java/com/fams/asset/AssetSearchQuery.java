package com.fams.asset;

import java.time.LocalDate;
import java.util.Set;

/** Validated asset ledger criteria shared by list, count and export. */
record AssetSearchQuery(
        String assetCode, String name, String serialNumber, Long assetCategoryId,
        String lifecycle, String exception, String usageMode, Long warehouseId, Long locationId,
        Long organizationId, Long usingOrganizationId, Long responsibleEmployeeId,
        Long departmentResponsibleEmployeeId, LocalDate inboundDateFrom, LocalDate inboundDateTo,
        LocalDate lastInventoryDateFrom, LocalDate lastInventoryDateTo, LocalDate inventoryBefore,
        Boolean longUninventoried, Long currentProcessorId, BusinessReference businessReference,
        BorrowOverdue borrowOverdue, Set<String> filterFields) {

    record BusinessReference(long id, String number) {}

    record BorrowOverdue(boolean expected, LocalDate earliest, LocalDate latest, String datesByZone) {}
}
