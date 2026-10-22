package com.offchain.ledger.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Micrometer meters for the ledger. Tagged meters are cached so the hot path does a map lookup
 * instead of a registry lookup per event.
 */
@Component
public class LedgerMetrics {

    private final MeterRegistry registry;
    private final Timer journalAppend;
    private final Timer stateApply;
    private final Timer replay;
    private final Counter duplicates;
    private final Counter replayApplied;
    private final Counter replaySkipped;
    private final Counter backpressure;
    private final Map<String, Timer> commandLatency = new ConcurrentHashMap<>();
    private final Map<String, Counter> events = new ConcurrentHashMap<>();
    private final Map<String, Counter> postingsByCurrency = new ConcurrentHashMap<>();

    @Autowired
    public LedgerMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.journalAppend = latencyTimer("ledger.journal.append", "Chronicle Queue append latency").register(registry);
        this.stateApply = latencyTimer("ledger.state.apply", "Hazelcast state apply latency").register(registry);
        this.replay = Timer.builder("ledger.replay").description("Journal replay duration").register(registry);
        this.duplicates = Counter.builder("ledger.commands.duplicate")
                .description("Idempotent re-submissions of an already posted txId").register(registry);
        this.replayApplied = Counter.builder("ledger.replay.events").tag("outcome", "applied").register(registry);
        this.replaySkipped = Counter.builder("ledger.replay.events").tag("outcome", "skipped").register(registry);
        this.backpressure = Counter.builder("ledger.commands.backpressure")
                .description("Commands refused because the ring buffer was full").register(registry);
    }

    public void gauge(String name, Supplier<Number> value) {
        io.micrometer.core.instrument.Gauge.builder(name, value).register(registry);
    }

    public void recordCommand(String command, String status, long elapsedNanos) {
        commandLatency.computeIfAbsent(command + ':' + status, k ->
                latencyTimer("ledger.command.latency", "End-to-end command latency incl. ring buffer wait")
                        .tag("command", command).tag("status", status).register(registry))
                .record(elapsedNanos, TimeUnit.NANOSECONDS);
    }

    public void recordJournalAppend(long elapsedNanos) {
        journalAppend.record(elapsedNanos, TimeUnit.NANOSECONDS);
    }

    public void recordStateApply(long elapsedNanos) {
        stateApply.record(elapsedNanos, TimeUnit.NANOSECONDS);
    }

    public void recordReplay(long elapsedNanos, long applied, long skipped) {
        replay.record(elapsedNanos, TimeUnit.NANOSECONDS);
        replayApplied.increment(applied);
        replaySkipped.increment(skipped);
    }

    public void event(String type) {
        events.computeIfAbsent(type, t -> Counter.builder("ledger.events").tag("type", t).register(registry)).increment();
    }

    public void posting(String currency) {
        postingsByCurrency.computeIfAbsent(currency, c ->
                Counter.builder("ledger.postings").tag("currency", c).register(registry)).increment();
    }

    public void duplicate() {
        duplicates.increment();
    }

    public void backpressure() {
        backpressure.increment();
    }

    private static Timer.Builder latencyTimer(String name, String description) {
        return Timer.builder(name)
                .description(description)
                .publishPercentiles(0.5, 0.99, 0.999)
                .publishPercentileHistogram();
    }
}
