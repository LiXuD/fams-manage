package com.fams.persistence;

import org.springframework.dao.CannotAcquireLockException;

import java.util.function.Supplier;

/** Re-enter the service transaction once on lock contention. All other failures propagate. */
public final class LockRetry {
    private LockRetry() { }

    public static <T> T retry(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (CannotAcquireLockException firstConflict) {
            return operation.get();
        }
    }
}
