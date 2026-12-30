package com.fams.reminder;

import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.contains;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class ReminderSourceBoundaryTest {
    private static final Instant NOW = Instant.parse("2026-01-01T16:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 1, 2);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final ReminderScanRepository source = mock(ReminderScanRepository.class);
    private final BusinessReminderService service = new BusinessReminderService(db, source, new ObjectMapper(),
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void receiptWithoutEmployeeOrSnapshotZoneUsesAdministratorAndShanghaiTime() {
        var deadline = LocalDateTime.ofInstant(NOW.plusSeconds(86400), ZoneOffset.UTC);
        when(source.receipts(0)).thenReturn(List.of(new ReminderScanRepository.ReceiptDue(7, deadline, null, "{}")));
        service.scan();
        verify(source, never()).enabledAccountForEmployee(anyLong());
        verifyAdminReminder("REQUISITION_ALLOCATION", "HANDOVER_RECEIPT", NOW.plusSeconds(86400), "DUE_IN_24_HOURS");
    }

    @Test
    void inventoryWithoutZoneUsesConfiguredBusinessDay() {
        when(source.activeParameterSnapshot()).thenReturn("{\"timezone\":\"Asia/Tokyo\"}");
        var deadline = LocalDateTime.of(2026, 1, 2, 15, 0);
        when(source.inventory(0)).thenReturn(List.of(new ReminderScanRepository.InventoryDue(7, deadline, null)));
        service.scan();
        verifyAdminReminder("INVENTORY_TASK", "INVENTORY_COMPLETION", deadline.toInstant(ZoneOffset.UTC),
                "DUE_IN_1_DAY");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"reviewTimezone\":\"UTC\",\"reviewDate\":\"2026-01-01\"}"})
    void missingOrSupersededReviewTimeZoneUsesActiveBusinessDay(String event) {
        when(source.lossReviews(0)).thenReturn(List.of(new ReminderScanRepository.LossDue(7, TODAY.plusDays(1),
                null, event)));
        service.scan();
        verifyAdminReminder("LOST_REPORT", "LOSS_REVIEW", Instant.parse("2026-01-03T16:00:00Z"), "DUE_IN_1_DAY");
    }

    private void verifyAdminReminder(String type, String stage, Instant deadline, String tier) {
        verify(db).update(contains("INSERT INTO fams_business_reminder"), eq(type), eq(7L), eq(stage),
                eq(Timestamp.from(deadline)), eq(TODAY), eq(TODAY), eq(tier), eq("ASSET_ADMIN"), isNull(),
                eq(Timestamp.from(NOW)));
    }
}
