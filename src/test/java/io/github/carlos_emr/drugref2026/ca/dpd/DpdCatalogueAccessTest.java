/* Copyright (c) 2026 CARLOS EMR Project Contributors. SPDX-License-Identifier: AGPL-3.0-or-later */
package io.github.carlos_emr.drugref2026.ca.dpd;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DpdCatalogueAccessTest {
    @Test
    void drainsExistingReadersAndRefusesNewReadersDuringRebuild() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch finishRead = new CountDownLatch(1);
        CountDownLatch attemptingRebuild = new CountDownLatch(1);
        CountDownLatch rebuilding = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var reader = pool.submit(() -> DpdCatalogueAccess.read(() -> {
                reading.countDown();
                await(finishRead);
                return "previous generation";
            }));
            try {
                await(reading);
                assertThat(DpdCatalogueAccess.read(() -> "concurrent reader")).isEqualTo("concurrent reader");
                var update = pool.submit(() -> {
                    attemptingRebuild.countDown();
                    try (var generation = DpdCatalogueAccess.beginUpdate()) {
                        rebuilding.countDown();
                        await(commit);
                        generation.markComplete();
                    }
                });

                await(attemptingRebuild);
                assertThat(rebuilding.await(100, TimeUnit.MILLISECONDS)).isFalse();
                finishRead.countDown();
                assertThat(reader.get(5, TimeUnit.SECONDS)).isEqualTo("previous generation");
                await(rebuilding);
                assertThatThrownBy(() -> DpdCatalogueAccess.read(() -> "partial generation"))
                        .isInstanceOf(IllegalStateException.class);

                commit.countDown();
                update.get(5, TimeUnit.SECONDS);
                assertThat(DpdCatalogueAccess.read(() -> "current generation")).isEqualTo("current generation");
            } finally {
                finishRead.countDown();
                commit.countDown();
            }
        }
    }

    @Test
    void failedRecoveryKeepsTheCatalogueUnavailableUntilItIsRestored() {
        try {
            try (var failed = DpdCatalogueAccess.beginUpdate()) {
                // Closing without a completed generation models a failed recovery.
            }
            assertThatThrownBy(() -> DpdCatalogueAccess.read(() -> "partial generation"))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            try (var recovered = DpdCatalogueAccess.beginUpdate()) {
                recovered.markComplete();
            }
        }
        assertThat(DpdCatalogueAccess.read(() -> "restored generation")).isEqualTo("restored generation");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted while waiting for the catalogue fixture", interrupted);
        }
    }
}
