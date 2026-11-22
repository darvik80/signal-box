package dev.cogitor.signal.util;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

/**
 * One immutable value rebuilt from an expensive source and reused until it expires.
 *
 * <p>The classification pipeline reads the same few configuration rows for every message of a batch, and the
 * UI writes them from time to time. A short TTL plus an explicit {@link #invalidate()} gives hot reload without
 * a query per message: a change made in the browser is visible immediately, and one made directly in the
 * database within {@code ttl} anyway.
 *
 * <p>Reload is serialised, so a burst of concurrent readers pays for the source once. The loader must never
 * return {@code null}; an empty collection is the correct way to model "nothing configured".
 *
 * <p>Not thread-safe loaders are fine: only one thread ever runs the loader at a time.
 */
public final class TtlCache<T> {

    private final Duration ttl;
    private final Supplier<T> loader;
    private final Supplier<Instant> clock;
    private volatile Entry<T> entry;

    public TtlCache(Duration ttl, Supplier<T> loader) {
        this(ttl, loader, Instant::now);
    }

    /**
     * Test seam: a controllable clock makes the expiry behaviour provable without sleeping.
     */
    TtlCache(Duration ttl, Supplier<T> loader, Supplier<Instant> clock) {
        this.ttl = ttl;
        this.loader = loader;
        this.clock = clock;
    }

    public T get() {
        Entry<T> current = entry;
        if (current == null || current.expiresAt().isBefore(clock.get())) {
            current = reload();
        }
        return current.value();
    }

    /**
     * Drops the value, so the next reader rebuilds it. Called by every write path that owns the data.
     */
    public synchronized void invalidate() {
        entry = null;
    }

    private synchronized Entry<T> reload() {
        Instant now = clock.get();
        Entry<T> current = entry;
        if (current == null || current.expiresAt().isBefore(now)) {
            current = new Entry<>(loader.get(), now.plus(ttl));
            entry = current;
        }
        return current;
    }

    private record Entry<T>(T value, Instant expiresAt) {
    }
}
