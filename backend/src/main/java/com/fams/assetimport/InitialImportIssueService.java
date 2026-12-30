package com.fams.assetimport;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Profile("fams-product")
@Service
class InitialImportIssueService {
    private static final int PAGE_SIZE = 50;
    private static final int MAX_SHEET_ROW = 20001;
    private static final int MAX_REASON_LENGTH = 1000;
    private static final int MAX_COLUMN_LENGTH = 512;
    private static final int MAX_AGE_DAYS = 365000;
    private static final Instant DATABASE_MINIMUM = Instant.parse("1000-01-01T00:00:00Z");
    private static final Instant DATABASE_MAXIMUM = Instant.parse("9999-12-31T23:59:59.999Z");

    record Filters(UUID batchId, Integer sheetRow, String missingColumn, Long operatorId,
                   Instant firstSeenFrom, Instant firstSeenBefore, Integer minimumAgeDays,
                   boolean overdue, int page) {}

    record Problem(String column, String reason) {}

    record Item(String id, UUID batchId, int sheetRow, String operatorId, String operatorName,
                Instant firstSeenAt, long ageDays, Instant dueAt, boolean overdue,
                List<Problem> problems, long version, String reason, LocalDate nextDate, Instant nextDueAt) {}

    record Page(List<Item> items, long total, int page, int pageSize) {}

    record FollowUpRequest(String reason, LocalDate nextDate) {}

    record FollowUpReceipt(String issueId, long version, LocalDate nextDate, Instant nextDueAt) {}

    private final InitialImportIssueRepository issues;
    private final RequisitionActorContext identities;
    private final ObjectMapper json;
    private final Clock clock;

    InitialImportIssueService(InitialImportIssueRepository issues, RequisitionActorContext identities,
                              ObjectMapper json, Clock clock) {
        this.issues = issues;
        this.identities = identities;
        this.json = json;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Page list(Filters filters, Long owningOperator) {
        validate(filters);
        Instant now = clock.instant();
        var search = new InitialImportIssueRepository.Search(
                filters.batchId() == null ? null : filters.batchId().toString(), filters.sheetRow(),
                filters.missingColumn(), owningOperator == null ? filters.operatorId() : owningOperator,
                utc(filters.firstSeenFrom()), utc(filters.firstSeenBefore()),
                filters.minimumAgeDays() == null ? null : utc(now.minus(filters.minimumAgeDays(), ChronoUnit.DAYS)),
                filters.overdue(), utc(now), (filters.page() - 1L) * PAGE_SIZE, PAGE_SIZE);
        return new Page(issues.find(search).stream().map(row -> item(row, now)).toList(),
                issues.count(search), filters.page(), PAGE_SIZE);
    }

    @Transactional
    public FollowUpReceipt followUp(RequisitionActorContext.Actor actor, long issueId,
                                    long expectedVersion, FollowUpRequest command) {
        var current = identities.revalidateLocked(actor);
        if (!current.has(Role.ASSET_ADMIN)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "AUTH_FORBIDDEN");
        }
        if (issueId < 1 || expectedVersion < 0 || command.nextDate() == null || command.reason() == null
                || command.reason().isBlank() || command.reason().strip().length() > MAX_REASON_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ASSET_IMPORT_FOLLOW_UP_INVALID");
        }
        String snapshot = issues.lockOpenIssue(issueId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "ASSET_IMPORT_ISSUE_NOT_FOUND"));
        long version = issues.currentVersion(issueId);
        if (version != expectedVersion) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "ASSET_IMPORT_ISSUE_VERSION_CONFLICT");
        }
        var calendar = InitialImportCalendar.read(json, snapshot);
        Instant now = clock.instant();
        Instant nextDue = command.nextDate().atStartOfDay(calendar.zone()).toInstant();
        if (!nextDue.isAfter(now) || command.nextDate().getYear() > 9999) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ASSET_IMPORT_FOLLOW_UP_DATE_INVALID");
        }
        issues.addFollowUp(new InitialImportIssueRepository.FollowUp(issueId, version + 1, current.id(),
                command.reason().strip(), command.nextDate(), utc(nextDue), utc(now)));
        return new FollowUpReceipt(Long.toString(issueId), version + 1, command.nextDate(), nextDue);
    }

    @Scheduled(fixedDelayString = "${fams.asset-import.issue-deadline-backfill-delay-ms:5000}")
    public void backfillIssueDeadlines() {
        var deadlines = issues.findOpenIssuesWithoutDeadline().stream().map(row -> {
            var calendar = InitialImportCalendar.read(json, row.calendarSnapshotJson());
            return new InitialImportIssueRepository.Deadline(row.id(),
                    utc(calendar.dueAt(row.firstSeenAt().toInstant(ZoneOffset.UTC))));
        }).toList();
        if (!deadlines.isEmpty()) {
            issues.setDeadlines(deadlines);
        }
    }

    private static void validate(Filters filters) {
        if (filters.page() < 1 || invalidSource(filters) || invalidTimeRange(filters)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ASSET_IMPORT_ISSUE_FILTER_INVALID");
        }
    }

    private static boolean invalidSource(Filters filters) {
        return filters.sheetRow() != null && (filters.sheetRow() < 2 || filters.sheetRow() > MAX_SHEET_ROW)
                || filters.operatorId() != null && filters.operatorId() < 1
                || filters.missingColumn() != null && (filters.missingColumn().isBlank()
                || filters.missingColumn().length() > MAX_COLUMN_LENGTH);
    }

    private static boolean invalidTimeRange(Filters filters) {
        return filters.minimumAgeDays() != null && (filters.minimumAgeDays() < 0
                || filters.minimumAgeDays() > MAX_AGE_DAYS)
                || outsideDatabaseRange(filters.firstSeenFrom()) || outsideDatabaseRange(filters.firstSeenBefore())
                || filters.firstSeenFrom() != null && filters.firstSeenBefore() != null
                && !filters.firstSeenFrom().isBefore(filters.firstSeenBefore());
    }

    private Item item(InitialImportIssueRepository.Row row, Instant now) {
        List<Problem> problems = new ArrayList<>();
        if (row.errorsJson() != null) {
            for (var error : json.readTree(row.errorsJson())) {
                problems.add(new Problem(error.path("column").asText(), error.path("reason").asText()));
            }
        }
        Instant firstSeen = row.firstSeenAt().toInstant(ZoneOffset.UTC);
        Instant due = row.dueAt() == null ? null : row.dueAt().toInstant(ZoneOffset.UTC);
        Instant nextDue = row.nextDueAt() == null ? null : row.nextDueAt().toInstant(ZoneOffset.UTC);
        Instant effectiveDeadline = nextDue == null ? due : nextDue;
        return new Item(Long.toString(row.id()), UUID.fromString(row.batchId()), row.sheetRow(),
                Long.toString(row.operatorId()),
                row.operatorName(), firstSeen, Math.max(0, ChronoUnit.DAYS.between(firstSeen, now)), due,
                effectiveDeadline != null && !effectiveDeadline.isAfter(now), List.copyOf(problems),
                row.version(), row.reason(), row.nextDate(), nextDue);
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static boolean outsideDatabaseRange(Instant value) {
        return value != null && (value.isBefore(DATABASE_MINIMUM) || value.isAfter(DATABASE_MAXIMUM));
    }
}
