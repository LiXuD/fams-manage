package com.fams.assetimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

class IssueFilterBoundaryTest {
    private static final Instant MIN = Instant.parse("1000-01-01T00:00:00Z");
    private static final Instant MAX = Instant.parse("9999-12-31T23:59:59.999Z");

    @Test
    void referenceAndTimeBoundariesAreInclusiveButEndMustFollowStart() {
        assertThatCode(() -> validate(20001, "列".repeat(512), 1L, MIN, MAX, 365000)).doesNotThrowAnyException();
        reject(20002, null, null, null, null, null);
        reject(null, " ", null, null, null, null);
        reject(null, "列".repeat(513), null, null, null, null);
        reject(null, null, 0L, null, null, null);
        reject(null, null, null, MIN.minusMillis(1), null, null);
        reject(null, null, null, null, MAX.plusMillis(1), null);
        reject(null, null, null, MAX, MAX, null);
        reject(null, null, null, null, null, 365001);
    }

    private void reject(Integer row, String column, Long operator, Instant from, Instant end, Integer age) {
        var error = assertThrows(ResponseStatusException.class, () -> validate(row, column, operator, from, end, age));
        assertThat(error.getStatusCode().value()).isEqualTo(400);
        assertThat(error.getReason()).isEqualTo("ASSET_IMPORT_ISSUE_FILTER_INVALID");
    }

    private void validate(Integer row, String column, Long operator, Instant from, Instant end, Integer age) {
        var input = new InitialImportIssueService.Filters(null, row, column, operator, from, end, age, false, 1);
        ReflectionTestUtils.invokeMethod(InitialImportIssueService.class, "validate", input);
    }
}
