package com.offchain.ledger.metrics;

import io.micrometer.core.instrument.Timer;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Cost of timing a call, isolated by timing something nearly free (a HashMap lookup):
 *
 * <ul>
 *   <li>{@code untimed}: the lookup alone, the floor</li>
 *   <li>{@code manualTryFinally}: the previous style, start/ok/try-finally written at the call site</li>
 *   <li>{@code latencyTimer}: the current style, {@code timer.time(() -> map.get(key))}</li>
 * </ul>
 *
 * Both timed variants record into identically configured Prometheus timers (percentiles plus
 * histogram, as in production), so the difference between them is the call style alone. The
 * lambda captures method parameters, as {@code LedgerState.read(map, key)} does.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class TimingOverheadBenchmark {

    private final Map<String, Long> map = new HashMap<>();
    private final Ticker ticker = Ticker.SYSTEM;
    private String key;
    private LatencyTimer latencyTimer;
    private Timer success;
    private Timer error;

    @Setup
    public void setUp() {
        for (long i = 0; i < 1_024; i++) {
            map.put("account-" + i, 1_000_000L + i);
        }
        key = "account-512";

        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        latencyTimer = new LatencyTimer(registry, ticker, "bench.lambda", "lambda style");
        success = LedgerMetrics.latencyTimer("bench.manual", "manual style").tag("outcome", "success").register(registry);
        error = LedgerMetrics.latencyTimer("bench.manual", "manual style").tag("outcome", "error").register(registry);
    }

    @Benchmark
    public Long untimed() {
        return map.get(key);
    }

    @Benchmark
    public Long manualTryFinally() {
        return manualRead(map, key);
    }

    @Benchmark
    public Long latencyTimer() {
        return lambdaRead(map, key);
    }

    private Long manualRead(Map<String, Long> source, String id) {
        long start = ticker.nanoTime();
        boolean ok = false;
        try {
            Long value = source.get(id);
            ok = true;
            return value;
        } finally {
            (ok ? success : error).record(ticker.elapsedSince(start), TimeUnit.NANOSECONDS);
        }
    }

    private Long lambdaRead(Map<String, Long> source, String id) {
        return latencyTimer.time(() -> source.get(id));
    }
}
