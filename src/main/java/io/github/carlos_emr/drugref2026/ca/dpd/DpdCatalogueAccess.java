/* Copyright (c) 2026 CARLOS EMR Project Contributors. SPDX-License-Identifier: AGPL-3.0-or-later */
package io.github.carlos_emr.drugref2026.ca.dpd;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/** Coordinates DIN reads with the webapp's in-place DPD rebuild. */
public final class DpdCatalogueAccess {
    private static final ReentrantReadWriteLock LOCK = new ReentrantReadWriteLock(true);
    private static boolean readable = true;

    private DpdCatalogueAccess() {
    }

    /** A read refused by the catalogue guard, before executing the lookup. */
    public static final class UnavailableException extends IllegalStateException {
        private UnavailableException(String reason) { super(reason); }
        private UnavailableException(String reason, Throwable cause) { super(reason, cause); }
    }

    /** Read one complete generation or fail if the catalogue is being rebuilt or needs recovery. */
    public static <T> T read(Supplier<T> lookup) {
        var read = LOCK.readLock();
        try {
            // The timed tryLock respects the fair lock's queued writer, even with a zero timeout.
            if (!read.tryLock(0, TimeUnit.SECONDS)) {
                throw new UnavailableException("The DPD catalogue is being rebuilt");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new UnavailableException("Interrupted while opening the DPD catalogue", interrupted);
        }
        try {
            if (!readable) {
                throw new UnavailableException("The DPD catalogue needs recovery");
            }
            return lookup.get();
        } finally {
            read.unlock();
        }
    }

    /** Drain existing readers before the first live table is renamed. */
    public static Update beginUpdate() {
        LOCK.writeLock().lock();
        return new Update();
    }

    /** Releases the catalogue to readers once a complete generation has been committed or restored. */
    public static final class Update implements AutoCloseable {
        private boolean complete;

        private Update() {
        }

        public void markComplete() {
            complete = true;
        }

        @Override
        public void close() {
            readable = complete;
            LOCK.writeLock().unlock();
        }
    }
}
