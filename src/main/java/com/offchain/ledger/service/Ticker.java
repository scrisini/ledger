package com.offchain.ledger.service;

/**
 * Monotonic time source for measuring how long something takes. Use {@link java.time.Clock} for
 * wall-clock time (event timestamps); use this for durations. Tests replace it with a fake that
 * they advance by hand.
 */
@FunctionalInterface
public interface Ticker {

    /** Reads {@link System#nanoTime()}: the only place the application calls it. */
    Ticker SYSTEM = System::nanoTime;

    /** Current reading in nanoseconds. Only differences between readings are meaningful. */
    long nanoTime();

    default long elapsedSince(long startNanos) {
        return nanoTime() - startNanos;
    }
}
