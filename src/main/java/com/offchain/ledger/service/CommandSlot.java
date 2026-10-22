package com.offchain.ledger.service;

import com.offchain.ledger.model.CommandResult;
import com.offchain.ledger.model.LedgerCommand;

import java.util.concurrent.CompletableFuture;

/** Pre-allocated, mutable ring buffer entry. Reused for every command that passes through its slot. */
public final class CommandSlot {

    LedgerCommand command;
    CompletableFuture<CommandResult> reply;
    /** {@link com.offchain.ledger.metrics.Ticker} reading when the command was published, for end-to-end latency. */
    long publishedAtNanos;
    CommandResult result;
    Throwable error;

    void set(LedgerCommand command, CompletableFuture<CommandResult> reply, long publishedAtNanos) {
        this.command = command;
        this.reply = reply;
        this.publishedAtNanos = publishedAtNanos;
        this.result = null;
        this.error = null;
    }

    void clear() {
        command = null;
        reply = null;
        result = null;
        error = null;
    }
}
