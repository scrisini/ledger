package com.offchain.ledger.service;

import com.lmax.disruptor.BlockingWaitStrategy;
import com.lmax.disruptor.BusySpinWaitStrategy;
import com.lmax.disruptor.InsufficientCapacityException;
import com.lmax.disruptor.RingBuffer;
import com.lmax.disruptor.SleepingWaitStrategy;
import com.lmax.disruptor.TimeoutException;
import com.lmax.disruptor.WaitStrategy;
import com.lmax.disruptor.YieldingWaitStrategy;
import com.lmax.disruptor.dsl.Disruptor;
import com.lmax.disruptor.dsl.ProducerType;
import com.offchain.ledger.config.LedgerProperties;
import com.offchain.ledger.logging.LogEvent;
import com.offchain.ledger.logging.RequestIds;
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
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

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
        disruptor = new Disruptor<>(CommandSlot::new, settings.ringSize(), namedThreads("ledger-processor", "ledger-reply"),
                ProducerType.MULTI, waitStrategy(settings.waitStrategy()));
        disruptor.handleEventsWith(processor).then(replyHandler);
        ringBuffer = disruptor.start();
        metrics.gauge("ledger.ringbuffer.remaining", ringBuffer::remainingCapacity);
        metrics.gauge("ledger.journal.seq", processor::lastJournaledSeq);
        LogEvent.ENGINE_STARTED.at(log)
                .with("ring_size", settings.ringSize()).with("wait_strategy", settings.waitStrategy()).log();
    }

    /**
     * Publishes a command; completes when it has been journaled and applied, or rejected.
     * Rejections complete normally with status {@code REJECTED}.
     */
    public CompletableFuture<CommandResult> submit(LedgerCommand command) {
        CompletableFuture<CommandResult> reply = new CompletableFuture<>();
        long sequence;
        try {
            sequence = ringBuffer.tryNext();
        } catch (InsufficientCapacityException full) {
            metrics.backpressure();
            LogEvent.RING_BUFFER_FULL.at(log)
                    .with("command", command.getClass().getSimpleName()).with("ring_size", settings.ringSize()).log();
            reply.completeExceptionally(new LedgerUnavailableException("ledger ring buffer is full; retry later"));
            return reply;
        }
        try {
            ringBuffer.get(sequence).set(command, reply, ticker.nanoTime(), RequestIds.current());
        } finally {
            ringBuffer.publish(sequence);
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
        String requestId = RequestIds.current();
        return submit(command)
                .orTimeout(commandTimeout.toMillis(), TimeUnit.MILLISECONDS)
                .handle((result, error) -> {
                    if (error != null) {
                        Throwable cause = error instanceof CompletionException ? error.getCause() : error;
                        if (cause instanceof java.util.concurrent.TimeoutException) {
                            metrics.timeout();
                            try (RequestIds.Scope ignored = RequestIds.bind(requestId)) {
                                LogEvent.COMMAND_TIMED_OUT.at(log)
                                        .with("command", command.getClass().getSimpleName())
                                        .with("timeout_ms", commandTimeout.toMillis())
                                        .log();
                            }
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

    /**
     * Drains the ring buffer. Micronaut calls this after the HTTP server has finished its requests
     * (nothing new can arrive) and before the journal and Hazelcast close (the beans this one
     * depends on), so it deliberately isn't a {@code GracefulShutdownCapable}: those run all at
     * once, alongside the server's drain, while requests may still be publishing commands.
     */
    @PreDestroy
    void stop() {
        if (disruptor == null) {
            return;
        }
        long drainMillis = settings.drainTimeout().toMillis();
        try {
            disruptor.shutdown(drainMillis, TimeUnit.MILLISECONDS);
            LogEvent.ENGINE_STOPPED.at(log).with("last_seq", processor.lastJournaledSeq()).log();
        } catch (TimeoutException e) {
            LogEvent.SHUTDOWN_DRAIN_TIMEOUT.at(log).with("drain_timeout_ms", drainMillis).log();
            disruptor.halt();
        }
    }

    /** Names the Disruptor's handler threads in the order it starts them, so logs show which stage wrote a line. */
    private static ThreadFactory namedThreads(String... names) {
        AtomicInteger next = new AtomicInteger();
        return task -> {
            int index = next.getAndIncrement();
            Thread thread = new Thread(task, index < names.length ? names[index] : "ledger-" + index);
            thread.setDaemon(true);
            return thread;
        };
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
