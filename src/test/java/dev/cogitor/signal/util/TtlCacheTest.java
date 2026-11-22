package dev.cogitor.signal.util;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The reload discipline every classification cache relies on: one load per TTL, one for all racing readers,
 * and an immediate reload after an explicit invalidation.
 */
class TtlCacheTest {

    private static final Duration TTL = Duration.ofSeconds(30);
    private static final Instant START = Instant.parse("2026-11-16T10:00:00Z");

    private final AtomicReference<Instant> now = new AtomicReference<>(START);
    private final AtomicInteger loads = new AtomicInteger();

    private final TtlCache<String> cache =
            new TtlCache<>(TTL, () -> "generation-" + loads.incrementAndGet(), now::get);

    @Test
    void servesTheSnapshotUntilTheTtlExpires() {
        assertThat(cache.get()).isEqualTo("generation-1");
        assertThat(cache.get()).isEqualTo("generation-1");

        now.set(START.plus(TTL).minusSeconds(1));
        assertThat(cache.get()).isEqualTo("generation-1");
        assertThat(loads).hasValue(1);

        now.set(START.plus(TTL).plusSeconds(1));
        assertThat(cache.get()).isEqualTo("generation-2");
        assertThat(loads).hasValue(2);
    }

    @Test
    void invalidationDropsTheSnapshot() {
        assertThat(cache.get()).isEqualTo("generation-1");

        cache.invalidate();

        assertThat(cache.get()).isEqualTo("generation-2");
        assertThat(loads).hasValue(2);
    }

    @Test
    void racingReadersLoadOnce() throws InterruptedException {
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            AtomicReference<String> seen = new AtomicReference<>();
            for (int i = 0; i < threads; i++) {
                pool.execute(() -> {
                    ready.countDown();
                    await(go);
                    seen.set(cache.get());
                });
            }
            ready.await(5, TimeUnit.SECONDS);
            go.countDown();
            pool.shutdown();
            pool.awaitTermination(5, TimeUnit.SECONDS);

            assertThat(seen.get()).isEqualTo("generation-1");
            assertThat(loads).hasValue(1);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
