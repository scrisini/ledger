package com.offchain.ledger.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Micrometer meters for the ledger, all named {@code ledger.<area>.<thing>}. Calls to a dependency
 * (Chronicle, Hazelcast) are timed with an {@code outcome=success|error} tag. Meters used on the
 * hot path are created up front, and tagged meters are cached, so recording is a field or map read.
 */
@Component
public class LedgerMetrics {

    /** A timed call to a dependency, with one pre-registered timer per outcome. */
    public static final class Dependency {
        private final Timer success;
        private final Timer error;

        private Dependency(MeterRegistry registry, String name, String description) {
            this.success = latencyTimer(name, description).tag("outcome", "success").register(registry);
            this.error = latencyTimer(name, description).tag("outcome", "error").register(registry);
        }

        public void record(long startNanos, boolean succeeded) {
            (succeeded ? success : error).record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
        }
    }

    private final MeterRegistry registry;
    private final Dependency journalAppend;
    private final Dependency journalRead;
    private final Dependency stateRead;
    private final Dependency stateApply;
    private final Counter journalEventsRead;
    private final Timer replay;
    private final Counter replayApplied;
    private final Counter replaySkipped;
    private final Counter duplicates;
    private final Counter backpressure;
    private final Counter timeouts;
    private final Map<String, Timer> commandLatency = new ConcurrentHashMap<>();
    private final Map<String, Counter> events = new ConcurrentHashMap<>();
    private final Map<String, Counter> postingsByCurrency = new ConcurrentHashMap<>();

    @Autowired
    public LedgerMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.journalAppend = new Dependency(registry, "ledger.journal.append", "Chronicle Queue append");
        this.journalRead = new Dependency(registry, "ledger.journal.read", "Chronicle Queue scan (replay, review)");
        this.stateRead = new Dependency(registry, "ledger.state.read", "Hazelcast read");
        this.stateApply = new Dependency(registry, "ledger.state.apply", "Hazelcast write of one event");
        this.journalEventsRead = Counter.builder("ledger.journal.events.read")
                .description("Events read back from the journal").register(registry);
        this.replay = Timer.builder("ledger.replay").description("Journal replay duration").register(registry);
        this.replayApplied = Counter.builder("ledger.replay.events").tag("result", "applied").register(registry);
        this.replaySkipped = Counter.builder("ledger.replay.events").tag("result", "skipped").register(registry);
        this.duplicates = Counter.builder("ledger.commands.duplicate")
                .description("Idempotent re-submissions of an already posted txId").register(registry);
        this.backpressure = Counter.builder("ledger.commands.backpressure")
                .description("Commands refused because the ring buffer was full").register(registry);
        this.timeouts = Counter.builder("ledger.commands.timeout")
                .description("Commands not completed within ledger.command-timeout").register(registry);
    }

    public Dependency journalAppend() {
        return journalAppend;
    }

    public Dependency journalRead() {
        return journalRead;
    }

    public Dependency stateRead() {
        return stateRead;
    }

    public Dependency stateApply() {
        return stateApply;
    }

    public void gauge(String name, Supplier<Number> value) {
        Gauge.builder(name, value).register(registry);
    }

    public void recordCommand(String command, String status, long elapsedNanos) {
        commandLatency.computeIfAbsent(command + ':' + status, k ->
                        latencyTimer("ledger.command.latency", "End-to-end command latency incl. ring buffer wait")
                                .tag("command", command).tag("status", status).register(registry))
                .record(elapsedNanos, TimeUnit.NANOSECONDS);
    }

    public void eventsRead(long count) {
        journalEventsRead.increment(count);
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

    public void timeout() {
        timeouts.increment();
    }

    private static Timer.Builder latencyTimer(String name, String description) {
        return Timer.builder(name)
                .description(description)
                .publishPercentiles(0.5, 0.95, 0.99, 0.999)
                .publishPercentileHistogram();
    }
}
