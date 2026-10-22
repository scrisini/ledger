package com.offchain.ledger.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Times a call and records it under {@code outcome=success} or, if it throws,
 * {@code outcome=error}. The exception is rethrown unchanged.
 *
 * <pre>{@code
 * Account account = metrics.stateRead().time(() -> accounts.get(id));
 * metrics.journalAppend().time(() -> write(event));
 * }</pre>
 */
public final class LatencyTimer {

    private final Ticker ticker;
    private final Timer success;
    private final Timer error;

    LatencyTimer(MeterRegistry registry, Ticker ticker, String name, String description) {
        this.ticker = ticker;
        this.success = LedgerMetrics.latencyTimer(name, description).tag("outcome", "success").register(registry);
        this.error = LedgerMetrics.latencyTimer(name, description).tag("outcome", "error").register(registry);
    }

    /** Runs {@code call}, records its latency and returns its result. */
    public <T> T time(Supplier<T> call) {
        long start = ticker.nanoTime();
        try {
            T result = call.get();
            record(success, start);
            return result;
        } catch (RuntimeException | Error e) {
            record(error, start);
            throw e;
        }
    }

    /** Runs {@code call} and records its latency. */
    public void time(Runnable call) {
        time(() -> {
            call.run();
            return null;
        });
    }

    private void record(Timer timer, long start) {
        timer.record(ticker.elapsedSince(start), TimeUnit.NANOSECONDS);
    }
}
