package com.offchain.ledger.service;

import com.lmax.disruptor.BlockingWaitStrategy;
import com.lmax.disruptor.BusySpinWaitStrategy;
import com.lmax.disruptor.RingBuffer;
import com.lmax.disruptor.SleepingWaitStrategy;
import com.lmax.disruptor.TimeoutException;
import com.lmax.disruptor.WaitStrategy;
import com.lmax.disruptor.YieldingWaitStrategy;
import com.lmax.disruptor.dsl.Disruptor;
import com.lmax.disruptor.dsl.ProducerType;
import com.lmax.disruptor.util.DaemonThreadFactory;
import com.offchain.ledger.config.LedgerProperties;
import com.offchain.ledger.metrics.LedgerMetrics;
import com.offchain.ledger.metrics.Ticker;
import com.offchain.ledger.model.CommandResult;
import com.offchain.ledger.model.LedgerCommand;
import io.micronaut.context.annotation.Context;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/**
 * Entry point for all ledger mutations. Commands from any number of request threads are published
 * to a Disruptor ring buffer and consumed by the single-writer {@link LedgerProcessor}, then by
 * the {@link ReplyHandler}.
 */
@Slf4j
@Service
@Context // eager: recover state from the journal and start the ring buffer at startup, not on first request
public class LedgerEngine {

    private final LedgerProcessor processor;
    private final ReplyHandler replyHandler;
    private final LedgerMetrics metrics;
    private final Ticker ticker;
    private final LedgerProperties.Disruptor settings;
    private final Duration commandTimeout;

    private Disruptor<CommandSlot> disruptor;
    private RingBuffer<CommandSlot> ringBuffer;

    @Autowired
    public LedgerEngine(LedgerProcessor processor, ReplyHandler replyHandler, LedgerMetrics metrics,
                        Ticker ticker, LedgerProperties properties) {
        this.processor = processor;
        this.replyHandler = replyHandler;
        this.metrics = metrics;
        this.ticker = ticker;
        this.settings = properties.disruptor();
        this.commandTimeout = properties.commandTimeout();
    }

    @PostConstruct
    void start() {
        processor.recover();
        disruptor = new Disruptor<>(CommandSlot::new, settings.ringSize(), DaemonThreadFactory.INSTANCE,
                ProducerType.MULTI, waitStrategy(settings.waitStrategy()));
        disruptor.handleEventsWith(processor).then(replyHandler);
        ringBuffer = disruptor.start();
        metrics.gauge("ledger.ringbuffer.remaining", ringBuffer::remainingCapacity);
        metrics.gauge("ledger.journal.seq", processor::lastJournaledSeq);
        log.info("Ledger engine started: ring size {}, wait strategy {}", settings.ringSize(), settings.waitStrategy());
    }

    /**
     * Publishes a command; completes when it has been journaled and applied, or rejected.
     * Rejections complete normally with status {@code REJECTED}.
     */
    public CompletableFuture<CommandResult> submit(LedgerCommand command) {
        CompletableFuture<CommandResult> reply = new CompletableFuture<>();
        boolean published = ringBuffer.tryPublishEvent(
                (slot, seq, cmd, future, publishedAt) -> slot.set(cmd, future, publishedAt),
                command, reply, ticker.nanoTime());
        if (!published) {
            metrics.backpressure();
            reply.completeExceptionally(new LedgerUnavailableException("ledger ring buffer is full; retry later"));
        }
        return reply;
    }

    /**
     * Like {@link #submit}, for callers that want domain exceptions: fails with
     * {@link CommandRejectedException} on rejection and {@link LedgerUnavailableException} if the
     * command isn't completed within {@code ledger.command-timeout}. A timed-out command may still
     * be applied later; resubmitting with the same txId is safe.
     */
    public CompletableFuture<CommandResult> execute(LedgerCommand command) {
        return submit(command)
                .orTimeout(commandTimeout.toMillis(), TimeUnit.MILLISECONDS)
                .handle((result, error) -> {
                    if (error != null) {
                        Throwable cause = error instanceof CompletionException ? error.getCause() : error;
                        if (cause instanceof java.util.concurrent.TimeoutException) {
                            metrics.timeout();
                            throw new LedgerUnavailableException("command not completed within " + commandTimeout, cause);
                        }
                        throw cause instanceof RuntimeException re ? re : new CompletionException(cause);
                    }
                    if (result.status() == CommandResult.Status.REJECTED) {
                        throw new CommandRejectedException(result);
                    }
                    return result;
                });
    }

    @PreDestroy
    void stop() {
        if (disruptor == null) {
            return;
        }
        try {
            disruptor.shutdown(10, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            log.warn("Ledger engine did not drain within 10s; halting");
            disruptor.halt();
        }
    }

    private static WaitStrategy waitStrategy(LedgerProperties.WaitStrategy strategy) {
        return switch (strategy) {
            case BUSY_SPIN -> new BusySpinWaitStrategy();
            case YIELDING -> new YieldingWaitStrategy();
            case SLEEPING -> new SleepingWaitStrategy();
            case BLOCKING -> new BlockingWaitStrategy();
        };
    }
}
