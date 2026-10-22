package com.offchain.ledger.service;

import com.lmax.disruptor.EventHandler;
import com.offchain.ledger.service.LedgerMetrics;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Second Disruptor stage: completes caller futures and records end-to-end latency, keeping
 * that work (and any continuations callers attach) off the single-writer thread.
 */
@Component
public class ReplyHandler implements EventHandler<CommandSlot> {

    private final LedgerMetrics metrics;

    @Autowired
    public ReplyHandler(LedgerMetrics metrics) {
        this.metrics = metrics;
    }

    @Override
    public void onEvent(CommandSlot slot, long sequence, boolean endOfBatch) {
        String command = slot.command.getClass().getSimpleName();
        if (slot.error != null) {
            metrics.recordCommand(command, "ERROR", System.nanoTime() - slot.publishedNanos);
            slot.reply.completeExceptionally(slot.error);
        } else {
            metrics.recordCommand(command, slot.result.status().name(), System.nanoTime() - slot.publishedNanos);
            slot.reply.complete(slot.result);
        }
        slot.clear();
    }
}
