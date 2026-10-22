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
 * (Chronicle, Hazelcast) go through a {@link LatencyTimer}, which tags them
 * {@code outcome=success|error}. Durations come from the injected {@link Ticker}. Meters on the
 * hot path are created up front, and tagged meters are cached, so recording is a field or map read.
 */
@Component
public class LedgerMetrics {

    private final MeterRegistry registry;
    private final Ticker ticker;

    private final LatencyTimer journalAppend;
    private final LatencyTimer journalRead;
    private final LatencyTimer stateRead;
    private final LatencyTimer stateWrite;
    private final LatencyTimer replay;

    private final Counter journalEventsRead;
    private final Counter replayApplied;
    private final Counter replaySkipped;
    private final Counter duplicates;
    private final Counter backpressure;
    private final Counter timeouts;

    private final Map<String, Timer> commandLatency = new ConcurrentHashMap<>();
    private final Map<String, Counter> events = new ConcurrentHashMap<>();
    private final Map<String, Counter> postingsByCurrency = new ConcurrentHashMap<>();

    @Autowired
    public LedgerMetrics(MeterRegistry registry, Ticker ticker) {
        this.registry = registry;
        this.ticker = ticker;

        this.journalAppend = latency("ledger.journal.append", "Chronicle Queue append");
        this.journalRead = latency("ledger.journal.read", "Chronicle Queue read (replay, review, last seq)");
        this.stateRead = latency("ledger.state.read", "Hazelcast read");
        this.stateWrite = latency("ledger.state.apply", "Hazelcast write (one event, or a reset)");
        this.replay = latency("ledger.replay", "Journal replay into Hazelcast");

        this.journalEventsRead = counter("ledger.journal.events.read", "Events read back from the journal");
        this.replayApplied = Counter.builder("ledger.replay.events").tag("result", "applied").register(registry);
        this.replaySkipped = Counter.builder("ledger.replay.events").tag("result", "skipped").register(registry);
        this.duplicates = counter("ledger.commands.duplicate", "Idempotent re-submissions of an already posted txId");
        this.backpressure = counter("ledger.commands.backpressure", "Commands refused because the ring buffer was full");
        this.timeouts = counter("ledger.commands.timeout", "Commands not completed within ledger.command-timeout");
    }

    // ---- timed calls to dependencies

    public LatencyTimer journalAppend() {
        return journalAppend;
    }

    public LatencyTimer journalRead() {
        return journalRead;
    }

    public LatencyTimer stateRead() {
        return stateRead;
    }

    public LatencyTimer stateWrite() {
        return stateWrite;
    }

    public LatencyTimer replay() {
        return replay;
    }

    // ---- commands

    /** Records the latency of a command, from when it was published to the ring buffer until now. */
    public void commandCompleted(String command, String status, long publishedAtNanos) {
        commandTimer(command, status).record(ticker.elapsedSince(publishedAtNanos), TimeUnit.NANOSECONDS);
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

    // ---- what moves through the ledger

    public void event(String type) {
        events.computeIfAbsent(type, t -> Counter.builder("ledger.events").tag("type", t).register(registry)).increment();
    }

    public void posting(String currency) {
        postingsByCurrency.computeIfAbsent(currency, c ->
                Counter.builder("ledger.postings").tag("currency", c).register(registry)).increment();
    }

    public void eventsRead(long count) {
        journalEventsRead.increment(count);
    }

    public void replayed(long applied, long skipped) {
        replayApplied.increment(applied);
        replaySkipped.increment(skipped);
    }

    public void gauge(String name, Supplier<Number> value) {
        Gauge.builder(name, value).register(registry);
    }

    // ---- meter construction

    static Timer.Builder latencyTimer(String name, String description) {
        return Timer.builder(name)
                .description(description)
                .publishPercentiles(0.5, 0.95, 0.99, 0.999)
                .publishPercentileHistogram();
    }

    private LatencyTimer latency(String name, String description) {
        return new LatencyTimer(registry, ticker, name, description);
    }

    private Counter counter(String name, String description) {
        return Counter.builder(name).description(description).register(registry);
    }

    private Timer commandTimer(String command, String status) {
        return commandLatency.computeIfAbsent(command + ':' + status, key ->
                latencyTimer("ledger.command.latency", "End-to-end command latency incl. ring buffer wait")
                        .tag("command", command)
                        .tag("status", status)
                        .register(registry));
    }
}
