package com.fams.reminder;

import com.fams.masterdata.BusinessCalendar;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * In-app notice ladder for stages that have no owner-specific business todo. One row per object, stage,
 * frozen deadline, tier, occurrence date and recipient, so a repeated or restarted scan never notifies twice.
 */
@Service
@Profile("fams-product")
public class BusinessReminderService {
    private static final ZoneId FALLBACK_ZONE = ZoneId.of("Asia/Shanghai");
    private static final long DAY_SECONDS = 86_400L;

    private final JdbcTemplate db;
    private final ReminderScanRepository repository;
    private final ObjectMapper json;
    private final Clock clock;

    BusinessReminderService(JdbcTemplate db, ReminderScanRepository repository, ObjectMapper json, Clock clock) {
        this.db = db;
        this.repository = repository;
        this.json = json;
        this.clock = clock;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void scan() {
        var zone = activeZone();
        inbound();
        receipts();
        transfers();
        inventory(zone);
        factoryReturns();
        overdueLoans();
        lossReviews(zone);
        dispositions(zone);
    }

    private void inbound() {
        each(repository::inbound,
                row -> {
                    var status = row.receiptStatus();
                    var zone = ZoneId.of(row.timezoneSnapshot());
                    var now = clock.instant();
                    var today = now.atZone(zone).toLocalDate();
                    var deadline = instant(switch (status) {
                        case "PENDING_ADMIN_DECISION" -> row.adminDecisionDueAt();
                        case "WAITING_WAREHOUSE_CLAIM" -> row.warehouseClaimDueAt();
                        default -> row.warehouseFirstExecutionDueAt();
                    });
                    var due = deadline.atZone(zone).toLocalDate();
                    var stage = switch (status) {
                        case "PENDING_ADMIN_DECISION" -> "ADMIN_DECISION";
                        case "WAITING_WAREHOUSE_CLAIM" -> "WAREHOUSE_CLAIM";
                        default -> "FIRST_EXECUTION";
                    };
                    var pool = "ADMIN_DECISION".equals(stage) ? "ASSET_ADMIN" : "WAREHOUSE_OPERATOR";
                    var upcoming = switch (stage) {
                        // One workday without an administrator decision is already worth a notice, because
                        // the decision deadline itself may still be several workdays away.
                        case "ADMIN_DECISION" -> List.of(
                                        new Tier("UNRESOLVED_AFTER_1_WORKDAY", BusinessCalendar.nthWorkday(
                                                json.readTree(row.snapshotJson()), zone,
                                                instant(row.submittedAt()), 1)),
                                        new Tier("DUE_TODAY", due));
                        case "WAREHOUSE_CLAIM" -> List.of(new Tier("DUE_IN_1_DAY", due.minusDays(1)));
                        default -> List.<Tier>of();
                    };
                    record("INBOUND", row.id(), stage, due, deadline, zone, pool, null, today, upcoming);
                    if (!now.isBefore(deadline)) {
                        recordInboundOverdue(row.id(), stage, deadline, due, today, pool, now);
                    }
                });
    }

    private void recordInboundOverdue(long id, String stage, Instant deadline, LocalDate due,
            LocalDate today, String pool, Instant now) {
        var cutoff = Timestamp.from(deadline);
        // Match the historical next-day row as well, preserving its ID and read receipts.
        db.update("""
                INSERT INTO fams_business_reminder (business_type,business_id,stage,deadline_at,notice_date,
                    reminder_business_date,reminder_type,recipient_pool_type,recipient_account_id,created_at)
                SELECT 'INBOUND', ?, ?, ?, ?, ?, 'OVERDUE', ?, NULL, ?
                WHERE NOT EXISTS (
                    SELECT 1 FROM fams_business_reminder
                    WHERE business_type='INBOUND' AND business_id=? AND stage=? AND deadline_at=?
                        AND reminder_type='OVERDUE' AND notice_date IN (?, ?) AND recipient_account_id IS NULL
                )
                ON DUPLICATE KEY UPDATE id=fams_business_reminder.id
                """, id, stage, cutoff, due, today, pool, Timestamp.from(now), id, stage, cutoff, due, due.plusDays(1));
    }

    private void receipts() {
        each(repository::receipts,
                row -> receipt(row, "REQUISITION_ALLOCATION"));
    }

    private void transfers() {
        each(repository::transfers,
                row -> receipt(row, "TRANSFER_ITEM"));
    }

    private void receipt(ReminderScanRepository.ReceiptDue row, String businessType) {
        var deadline = instant(row.receiptDeadlineAt());
        var zone = zone(row.snapshotJson());
        var today = clock.instant().atZone(zone).toLocalDate();
        var due = deadline.atZone(zone).toLocalDate();
        Long recipient = accountFor(row.employeeId());
        record(businessType, row.id(), "HANDOVER_RECEIPT", due, deadline, zone,
                recipient == null ? "ASSET_ADMIN" : "EMPLOYEE", recipient, today, List.of(
                        new Tier("DUE_IN_24_HOURS", Instant.ofEpochSecond(deadline.getEpochSecond() - DAY_SECONDS)
                                .atZone(zone).toLocalDate()),
                        new Tier("DUE_TODAY", due), new Tier("OVERDUE", due.plusDays(1))));
    }

    private void inventory(ZoneId fallback) {
        each(repository::inventory,
                row -> {
                    var zone = row.timezoneId() == null ? fallback
                            : ZoneId.of(row.timezoneId());
                    var today = clock.instant().atZone(zone).toLocalDate();
                    var deadline = instant(row.dueAt());
                    var due = deadline.atZone(zone).toLocalDate();
                    var tiers = List.of(new Tier("DUE_IN_3_DAYS", due.minusDays(3)),
                            new Tier("DUE_IN_1_DAY", due.minusDays(1)), new Tier("DUE_TODAY", due),
                            new Tier("OVERDUE", due.plusDays(1)));
                    var executors = repository.inventoryExecutors(row.id());
                    if (executors.isEmpty()) {
                        record("INVENTORY_TASK", row.id(), "INVENTORY_COMPLETION", due, deadline, zone,
                                "ASSET_ADMIN", null, today, tiers);
                    } else {
                        for (long executor : executors) {
                            record("INVENTORY_TASK", row.id(), "INVENTORY_COMPLETION", due, deadline, zone,
                                    "EMPLOYEE", executor, today, tiers);
                        }
                    }
                });
    }

    private void factoryReturns() {
        each(repository::factoryReturns,
                row -> {
                    var zone = ZoneId.of(row.timezoneId());
                    var today = clock.instant().atZone(zone).toLocalDate();
                    var due = row.expectedReturnDate();
                    long daysOverdue = today.toEpochDay() - due.toEpochDay();
                    // The first week is visible from its first day. Once a weekly bucket is due,
                    // write only that bucket so an upgrade cannot supersede it with an older notice.
                    var overdue = daysOverdue < 7
                            ? new Tier("OVERDUE", due.plusDays(1))
                            : new Tier("OVERDUE_EVERY_7_DAYS", due.plusDays(7 * (daysOverdue / 7)));
                    record("REPAIR_FACTORY_ROUND", row.id(), "FACTORY_RETURN", due, endOfDay(due, zone), zone,
                            "WAREHOUSE_OPERATOR", null, today, List.of(
                                    new Tier("DUE_IN_3_DAYS", due.minusDays(3)), new Tier("DUE_TODAY", due),
                                    overdue));
                    if (row.processorAccountId() != null) {
                        record("REPAIR_FACTORY_ROUND", row.id(), "FACTORY_RETURN", due,
                                endOfDay(due, zone), zone, "WAREHOUSE_OPERATOR", row.processorAccountId(), today,
                                List.of(new Tier("SMS_FALLBACK", due.plusDays(1))));
                    }
                });
    }

    private void overdueLoans() {
        each(repository::overdueLoans,
                row -> {
                    var zone = zone(row.parameterSnapshotJson());
                    var today = clock.instant().atZone(zone).toLocalDate();
                    var due = row.expectedReturnDate();
                    var overdueFrom = due.plusDays(1);
                    if (!today.isBefore(overdueFrom)) {
                        long days = ChronoUnit.DAYS.between(overdueFrom, today);
                        // The internal occurrence stores the effective due date as UTC midnight for SQL equality.
                        var dueKey = due.atStartOfDay(ZoneOffset.UTC).toInstant();
                        record("LOAN", row.id(), "LOAN_RETURN", due, dueKey, zone,
                                "EMPLOYEE", row.assigneeAccountId(), today,
                                List.of(new Tier("SMS_FALLBACK", overdueFrom.plusDays(days / 3 * 3))));
                    }
                });
    }

    private void lossReviews(ZoneId fallback) {
        each(repository::lossReviews,
                row -> {
                    var due = row.nextReviewDate();
                    ZoneId zone = fallback;
                    if (row.scheduleEvent() != null) {
                        var event = json.readTree(row.scheduleEvent());
                        var frozen = event.path("reviewTimezone").asText("");
                        if (!frozen.isBlank() && due.toString().equals(event.path("reviewDate").asText())) {
                            zone = ZoneId.of(frozen);
                        }
                    }
                    var today = clock.instant().atZone(zone).toLocalDate();
                    Long processor = row.processorAccountId();
                    record("LOST_REPORT", row.id(), "LOSS_REVIEW", due, endOfDay(due, zone), zone,
                            processor == null ? "ASSET_ADMIN" : "WAREHOUSE_OPERATOR", processor, today,
                            List.of(new Tier("DUE_IN_1_DAY", due.minusDays(1)), new Tier("OVERDUE", due.plusDays(1))));
                });
    }

    private void dispositions(ZoneId fallback) {
        each(repository::dispositions,
                row -> {
                    var due = row.dueDate();
                    var zone = row.dueTimezone() == null ? fallback : ZoneId.of(row.dueTimezone());
                    var deadline = row.dueAt() == null ? endOfDay(due, zone) : instant(row.dueAt());
                    var today = clock.instant().atZone(zone).toLocalDate();
                    record("SCRAP", row.id(), "SCRAP_DISPOSITION", due, deadline, zone,
                            "WAREHOUSE_OPERATOR", row.processorAccountId(), today,
                            List.of(new Tier("DUE_IN_3_DAYS", due.minusDays(3)), new Tier("DUE_TODAY", due),
                                    new Tier("OVERDUE", due.plusDays(1))));
                });
    }

    private void record(String businessType, long businessId, String stage, LocalDate due, Instant deadlineAt,
            ZoneId zone, String pool, Long recipient, LocalDate today, List<Tier> tiers) {
        var created = Timestamp.from(clock.instant());
        for (var tier : tiers) {
            if (today.isBefore(tier.noticeDate())) {
                continue;
            }
            db.update("INSERT INTO fams_business_reminder (business_type,business_id,stage,deadline_at,notice_date,"
                    + "reminder_business_date,reminder_type,recipient_pool_type,recipient_account_id,created_at)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE id=id", businessType, businessId, stage,
                    Timestamp.from(deadlineAt), tier.noticeDate(), today, tier.type(), pool, recipient, created);
        }
    }

    private <T extends ReminderScanRepository.Candidate> void each(LongFunction<List<T>> page, Consumer<T> consume) {
        long after = 0;
        while (true) {
            var rows = page.apply(after);
            if (rows.isEmpty()) {
                return;
            }
            rows.forEach(consume);
            after = rows.getLast().id();
        }
    }

    private ZoneId activeZone() {
        return zone(repository.activeParameterSnapshot());
    }

    private ZoneId zone(String snapshotJson) {
        if (snapshotJson == null) {
            return FALLBACK_ZONE;
        }
        JsonNode snapshot = json.readTree(snapshotJson);
        var timezone = snapshot.path("timezone").asText("");
        return timezone.isBlank() ? FALLBACK_ZONE : ZoneId.of(timezone);
    }

    private Instant endOfDay(LocalDate date, ZoneId zone) {
        return date.plusDays(1).atStartOfDay(zone).toInstant();
    }

    private Instant instant(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private Long accountFor(Long employeeId) {
        return employeeId == null ? null : repository.enabledAccountForEmployee(employeeId);
    }

    private record Tier(String type, LocalDate noticeDate) { }
}
