package com.fams.masterdata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class CatalogWritesTest {
    private static final Instant NOW = Instant.parse("2026-12-19T00:00:00Z");
    private final IdentityMasterDataRepository repository = mock(IdentityMasterDataRepository.class);
    private final CatalogWrites writes = new CatalogWrites(repository, new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void replayRejectsAChangedPayloadBeforeReadingTheStoredResponse() {
        assertTrue(writes.replay(1L, "update", "key", "digest", String.class).isEmpty());
        when(repository.findIdempotency(1L, "update", "key", NOW))
                .thenReturn(new IdempotencyRow("digest", "\"original\""));
        assertEquals("original", writes.replay(1L, "update", "key", "digest", String.class).orElseThrow());
        var failure = assertThrows(MasterDataOperationException.class,
                () -> writes.replay(1L, "update", "key", "other", String.class));
        assertEquals("MASTER_DATA_IDEMPOTENCY_CONFLICT", failure.code());
    }

    @Test
    void receiptRetainsResourceVersionAndExpiresAfterOneDay() {
        var target = new CatalogWrites.Target("BRAND", "17", 2L);
        when(repository.insertIdempotency(1L, "update", "key", "digest", 200, "\"result\"",
                "BRAND", 17L, 2L, NOW, NOW.plus(Duration.ofDays(1)))).thenReturn(1, 0);
        writes.record(1L, "update", "key", "digest", 200, "result", target);
        var failure = assertThrows(MasterDataOperationException.class,
                () -> writes.record(1L, "update", "key", "digest", 200, "result", target));
        assertEquals("MASTER_DATA_WRITE_CONFLICT", failure.code());
    }

    @Test
    void missingAuditWriteFailsTheOperation() {
        var failure = assertThrows(MasterDataOperationException.class,
                () -> writes.audit(1L, UUID.randomUUID(), "BRAND_UPDATED", 17L, NOW));
        assertEquals("MASTER_DATA_WRITE_CONFLICT", failure.code());
    }
}
