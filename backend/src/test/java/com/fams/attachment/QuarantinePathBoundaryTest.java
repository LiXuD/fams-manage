package com.fams.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

class QuarantinePathBoundaryTest {
    @Test
    void rootHasNoObjectNameAndCannotBeSelectedForRemoval() {
        var db = mock(JdbcTemplate.class);
        var storage = mock(AttachmentStorage.class);
        var service = new AttachmentReconciliationService(".", db, storage, null, Clock.systemUTC(),
                mock(PlatformTransactionManager.class));
        var root = Path.of(".").toAbsolutePath().getRoot();
        Boolean candidate = ReflectionTestUtils.invokeMethod(service, "candidate", root, Instant.EPOCH);
        assertThat(candidate).isFalse();
        verifyNoInteractions(db, storage);
    }
}
