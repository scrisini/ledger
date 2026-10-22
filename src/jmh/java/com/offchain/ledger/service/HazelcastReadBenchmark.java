package com.offchain.ledger.service;

import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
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
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import java.util.concurrent.TimeUnit;

/**
 * The same three variants as {@link TimingOverheadBenchmark}, around the call the ledger actually
 * times on its hot path: a read from an embedded, standalone Hazelcast member's {@code IMap}.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class HazelcastReadBenchmark {

    private final Ticker ticker = Ticker.SYSTEM;
    private HazelcastInstance hazelcast;
    private IMap<String, Long> map;
    private String key;
    private LatencyTimer latencyTimer;
    private Timer success;
    private Timer error;

    @Setup
    public void setUp() {
        Config config = new Config();
        config.setClusterName("bench-" + ProcessHandle.current().pid());
        config.setProperty("hazelcast.logging.type", "none");
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.getNetworkConfig().setPort(5901).setPortAutoIncrement(true);
        config.getNetworkConfig().getJoin().getMulticastConfig().setEnabled(false);
        config.getNetworkConfig().getJoin().getAutoDetectionConfig().setEnabled(false);
        hazelcast = Hazelcast.newHazelcastInstance(config);

        map = hazelcast.getMap("bench");
        for (long i = 0; i < 1_024; i++) {
            map.set("account-" + i, 1_000_000L + i);
        }
        key = "account-512";

        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        latencyTimer = new LatencyTimer(registry, ticker, "bench.lambda", "lambda style");
        success = LedgerMetrics.latencyTimer("bench.manual", "manual style").tag("outcome", "success").register(registry);
        error = LedgerMetrics.latencyTimer("bench.manual", "manual style").tag("outcome", "error").register(registry);
    }

    @TearDown
    public void tearDown() {
        hazelcast.shutdown();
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

    private Long manualRead(IMap<String, Long> source, String id) {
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

    private Long lambdaRead(IMap<String, Long> source, String id) {
        return latencyTimer.time(() -> source.get(id));
    }
}
