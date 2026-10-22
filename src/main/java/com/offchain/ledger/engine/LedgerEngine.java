package com.offchain.ledger.engine;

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
import com.offchain.ledger.command.CommandResult;
import com.offchain.ledger.command.LedgerCommand;
import com.offchain.ledger.metrics.LedgerMetrics;
import io.micronaut.context.annotation.Context;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.concurrent.CompletableFuture;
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
    private final int ringSize;
    private final String waitStrategy;

    private Disruptor<CommandSlot> disruptor;
    private RingBuffer<CommandSlot> ringBuffer;

    @Autowired
    public LedgerEngine(LedgerProcessor processor,
                        ReplyHandler replyHandler,
                        LedgerMetrics metrics,
                        @Value("${ledger.disruptor.ring-size:65536}") int ringSize,
                        @Value("${ledger.disruptor.wait-strategy:sleeping}") String waitStrategy) {
        this.processor = processor;
        this.replyHandler = replyHandler;
        this.metrics = metrics;
        this.ringSize = ringSize;
        this.waitStrategy = waitStrategy;
    }

    @PostConstruct
    void start() {
        processor.recover();
        disruptor = new Disruptor<>(CommandSlot::new, ringSize, DaemonThreadFactory.INSTANCE,
                ProducerType.MULTI, waitStrategy(waitStrategy));
        disruptor.handleEventsWith(processor).then(replyHandler);
        ringBuffer = disruptor.start();
        metrics.gauge("ledger.ringbuffer.remaining", ringBuffer::remainingCapacity);
        metrics.gauge("ledger.journal.seq", processor::lastJournaledSeq);
        log.info("Ledger engine started: ring size {}, wait strategy {}", ringSize, waitStrategy);
    }

    /** Publishes a command; completes when it has been journaled and applied (or rejected). */
    public CompletableFuture<CommandResult> submit(LedgerCommand command) {
        CompletableFuture<CommandResult> reply = new CompletableFuture<>();
        boolean published = ringBuffer.tryPublishEvent(
                (slot, seq, cmd, future, nanos) -> slot.set(cmd, future, nanos),
                command, reply, System.nanoTime());
        if (!published) {
            metrics.backpressure();
            reply.completeExceptionally(new EngineBusyException());
        }
        return reply;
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

    private static WaitStrategy waitStrategy(String name) {
        return switch (name.toLowerCase()) {
            case "busy-spin" -> new BusySpinWaitStrategy();
            case "yielding" -> new YieldingWaitStrategy();
            case "blocking" -> new BlockingWaitStrategy();
            case "sleeping" -> new SleepingWaitStrategy();
            default -> throw new IllegalArgumentException("Unknown wait strategy " + name);
        };
    }

    public static final class EngineBusyException extends RuntimeException {
        public EngineBusyException() {
            super("Ledger ring buffer is full; retry later");
        }
    }
}
