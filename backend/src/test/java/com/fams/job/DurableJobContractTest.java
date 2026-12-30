package com.fams.job;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;

class DurableJobContractTest {
    private static final String HASH = "a".repeat(64);
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final DurableJobRepository jobs = mock(DurableJobRepository.class);
    private final DurableJobService service = new DurableJobService(db, jobs, Clock.fixed(NOW, ZoneOffset.UTC));
    private final UUID id = UUID.randomUUID();
    private final Runnable write = mock(Runnable.class);
    private final DurableJobService.Claim claim = new DurableJobService.Claim(
            id, "IMPORT", "batch", 1, "worker", 2, 1, NOW.plusSeconds(10));

    @Test
    void submissionChecksBothTokensAndPayloadBeforeStorage() {
        for (String kind : new String[] {null, "", " ", "x".repeat(41)}) {
            invalid(kind, "key", 1, "batch", HASH);
        }
        invalid("IMPORT", "x".repeat(129), 1, "batch", HASH);
        invalid("IMPORT", "key", 0, "batch", HASH);
        invalid("IMPORT", "key", 1, null, HASH);
        invalid("IMPORT", "key", 1, " ", HASH);
        invalid("IMPORT", "key", 1, "x".repeat(129), HASH);
        invalid("IMPORT", "key", 1, "batch", null);
        invalid("IMPORT", "key", 1, "batch", "x".repeat(64));
        verifyNoInteractions(db, jobs);
    }

    private void invalid(String kind, String key, long actor, String reference, String hash) {
        assertThatThrownBy(() -> service.submit(kind, reference, actor, key, hash))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void repeatedKeyRequiresSameBusinessReferenceAndHash() {
        var other = new DurableJobRepository.Submission(id.toString(), "QUEUED", "other", HASH);
        var changed = new DurableJobRepository.Submission(id.toString(), "QUEUED", "batch", "b".repeat(64));
        when(jobs.lockSubmission(1, "IMPORT", "key")).thenReturn(other, changed);
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> service.submit("IMPORT", "batch", 1, "key", HASH))
                    .isInstanceOf(IllegalStateException.class).hasMessage("JOB_REQUEST_CONFLICT");
        }
    }

    @Test
    void rejectOutOfBoundsLeaseAndIncompleteCompletion() {
        for (Duration lease : new Duration[] {null, Duration.ofMillis(999), Duration.ofHours(1).plusMillis(1)}) {
            assertThatThrownBy(() -> service.claim("IMPORT", "worker", lease))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("Invalid job lease");
        }
        for (String result : new String[] {null, " ", "x".repeat(256)}) {
            assertThatThrownBy(() -> service.complete(claim, result, write)).hasMessage("Invalid completion");
        }
        assertThatThrownBy(() -> service.complete(claim, "result", null)).hasMessage("Invalid completion");
        assertThatThrownBy(() -> service.complete(null, "result", write)).hasMessage("Missing job claim");
        verifyNoInteractions(db, jobs, write);
    }

    @ParameterizedTest
    @CsvSource({",worker,IMPORT,batch,1,2,1", "FAILED,worker,IMPORT,batch,1,2,1",
            "RUNNING,other,IMPORT,batch,1,2,1", "RUNNING,worker,OTHER,batch,1,2,1",
            "RUNNING,worker,IMPORT,other,1,2,1", "RUNNING,worker,IMPORT,batch,3,2,1",
            "RUNNING,worker,IMPORT,batch,1,3,1", "RUNNING,worker,IMPORT,batch,1,2,0"})
    void mismatchedOrExpiredLeaseCannotWrite(String status, String owner, String kind, String reference,
            long actor, long generation, int seconds) {
        if (status != null) {
            when(jobs.lockLease(id)).thenReturn(new DurableJobRepository.Lease(status, owner, kind, reference,
                    actor, generation, LocalDateTime.ofInstant(NOW.plusSeconds(seconds), ZoneOffset.UTC), 1));
        }
        assertThatThrownBy(() -> service.complete(claim, "result", write)).hasMessage("JOB_LEASE_LOST");
        verifyNoInteractions(db, write);
    }

    @Test
    void leaseCheckedAgainAfterCallbackBeforeRecordingSuccess() {
        var lease = new DurableJobRepository.Lease("RUNNING", "worker", "IMPORT", "batch", 1, 2,
                LocalDateTime.ofInstant(NOW.plusSeconds(1), ZoneOffset.UTC), 1);
        when(jobs.lockLease(id)).thenReturn(lease).thenReturn(null);
        assertThatThrownBy(() -> service.complete(claim, "result", write)).hasMessage("JOB_LEASE_LOST");
        verify(write).run();
        verifyNoInteractions(db);
    }
}
