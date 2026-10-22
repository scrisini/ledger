package com.offchain.ledger;

import com.offchain.ledger.metrics.LedgerMetrics;
import com.offchain.ledger.metrics.Ticker;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LatencyTimerTest {

    /** A ticker that only moves when the test advances it. */
    private static final class ManualTicker implements Ticker {
        long now;

        @Override
        public long nanoTime() {
            return now;
        }

        void advance(long nanos) {
            now += nanos;
        }
    }

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ManualTicker ticker = new ManualTicker();
    private final LedgerMetrics metrics = new LedgerMetrics(registry, ticker);

    @Test
    void recordsHowLongASuccessfulCallTookAndReturnsItsResult() {
        String value = metrics.stateRead().time(() -> {
            ticker.advance(1_500);
            return "balance";
        });

        assertThat(value).isEqualTo("balance");
        assertThat(timer("ledger.state.read", "success").totalTime(NANOSECONDS)).isEqualTo(1_500);
        assertThat(timer("ledger.state.read", "error").count()).isZero();
    }

    @Test
    void recordsAFailedCallAsAnErrorAndRethrows() {
        IllegalStateException failure = new IllegalStateException("member left");

        assertThatThrownBy(() -> metrics.journalAppend().time(() -> {
            ticker.advance(700);
            throw failure;
        })).isSameAs(failure);

        assertThat(timer("ledger.journal.append", "error").totalTime(NANOSECONDS)).isEqualTo(700);
        assertThat(timer("ledger.journal.append", "success").count()).isZero();
    }

    @Test
    void timesCallsWithoutAResult() {
        metrics.stateWrite().time(() -> ticker.advance(250));

        assertThat(timer("ledger.state.apply", "success").totalTime(NANOSECONDS)).isEqualTo(250);
    }

    @Test
    void commandLatencyRunsFromPublishToCompletion() {
        long publishedAt = ticker.nanoTime();
        ticker.advance(42_000);

        metrics.commandCompleted("PostJournal", "ACCEPTED", publishedAt);

        Timer latency = registry.get("ledger.command.latency").tag("command", "PostJournal").tag("status", "ACCEPTED").timer();
        assertThat(latency.totalTime(NANOSECONDS)).isEqualTo(42_000);
    }

    private Timer timer(String name, String outcome) {
        return registry.get(name).tag("outcome", outcome).timer();
    }
}
