package com.offchain.ledger.engine;

import com.offchain.ledger.command.CommandResult;
import com.offchain.ledger.command.LedgerCommand;

import java.util.concurrent.CompletableFuture;

/** Pre-allocated, mutable ring buffer entry. Reused for every command that passes through its slot. */
public final class CommandSlot {

    LedgerCommand command;
    CompletableFuture<CommandResult> reply;
    long publishedNanos;
    CommandResult result;
    Throwable error;

    void set(LedgerCommand command, CompletableFuture<CommandResult> reply, long publishedNanos) {
        this.command = command;
        this.reply = reply;
        this.publishedNanos = publishedNanos;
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
