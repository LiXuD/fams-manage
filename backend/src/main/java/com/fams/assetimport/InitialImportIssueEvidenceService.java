package com.fams.assetimport;

import com.fams.auth.RequisitionActorContext;
import com.fams.auth.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

@Profile("fams-product")
@Service
class InitialImportIssueEvidenceService {
    private static final int PAGE_SIZE = 20;
    private static final Pattern REQUEST_KEY = Pattern.compile("[!-~]{16,128}");

    record Command(String fieldName, String detail) {}
    record Entry(String id, String recordedBy, String fieldName, String detail, Instant recordedAt) {}
    record History(List<Entry> items, String nextBeforeId) {}

    private final InitialImportIssueEvidenceRepository evidence;
    private final RequisitionActorContext identities;
    private final ObjectMapper json;
    private final Clock clock;

    InitialImportIssueEvidenceService(InitialImportIssueEvidenceRepository evidence,
                                      RequisitionActorContext identities, ObjectMapper json, Clock clock) {
        this.evidence = evidence;
        this.identities = identities;
        this.json = json;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public History history(long issueId, Long owner, long beforeId) {
        if (issueId < 1 || beforeId < 1) {
            throw invalid();
        }
        evidence.findSubject(issueId, owner).orElseThrow(InitialImportIssueEvidenceService::notFound);
        var rows = evidence.history(issueId, beforeId, PAGE_SIZE + 1);
        var entries = rows.stream().limit(PAGE_SIZE).map(InitialImportIssueEvidenceService::entry).toList();
        return new History(entries, rows.size() > PAGE_SIZE ? entries.getLast().id() : null);
    }

    @Transactional
    public Entry append(RequisitionActorContext.Actor actor, long issueId, String key, Command command) {
        var current = identities.revalidateLocked(actor);
        if (!current.has(Role.WAREHOUSE_OPERATOR)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "AUTH_FORBIDDEN");
        }
        if (issueId < 1 || !REQUEST_KEY.matcher(key).matches()
                || command.fieldName() == null || command.fieldName().isBlank() || command.fieldName().length() > 512
                || command.detail() == null || command.detail().isBlank() || command.detail().strip().length() > 2000) {
            throw invalid();
        }
        String text = command.detail().strip();
        var subject = evidence.lockOwnedSubject(issueId, current.id())
                .orElseThrow(InitialImportIssueEvidenceService::notFound);
        var replay = evidence.replay(issueId, current.id(), key);
        if (replay.isPresent()) {
            var prior = replay.get();
            if (!prior.fieldName().equals(command.fieldName()) || !prior.detail().equals(text)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "ASSET_IMPORT_EVIDENCE_KEY_CONFLICT");
            }
            return entry(prior);
        }
        if (subject.resolvedAt() != null || !matchesProblem(subject, command.fieldName())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "ASSET_IMPORT_EVIDENCE_SUBJECT_CHANGED");
        }
        var recorded = LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
        return entry(evidence.append(new InitialImportIssueEvidenceRepository.Append(
                issueId, current.id(), key, command.fieldName(), text, recorded)));
    }

    private boolean matchesProblem(InitialImportIssueEvidenceRepository.Subject subject, String field) {
        var errors = evidence.currentErrors(subject);
        if (errors.isPresent()) {
            for (var error : json.readTree(errors.get())) {
                if (field.equals(error.path("column").asText())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Entry entry(InitialImportIssueEvidenceRepository.Entry row) {
        return new Entry(Long.toString(row.id()), Long.toString(row.recordedBy()),
                row.fieldName(), row.detail(), row.recordedAt().toInstant(ZoneOffset.UTC));
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "ASSET_IMPORT_EVIDENCE_INVALID");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "ASSET_IMPORT_ISSUE_NOT_FOUND");
    }
}
