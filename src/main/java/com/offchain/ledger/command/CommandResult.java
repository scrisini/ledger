package com.offchain.ledger.command;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable
public record CommandResult(Status status, long seq, String reference, String message) {

    public enum Status {
        ACCEPTED,
        /** The txId was already posted; the original sequence is returned and nothing is re-applied. */
        DUPLICATE,
        REJECTED
    }

    public static CommandResult accepted(long seq, String reference) {
        return new CommandResult(Status.ACCEPTED, seq, reference, null);
    }

    public static CommandResult duplicate(long seq, String reference) {
        return new CommandResult(Status.DUPLICATE, seq, reference, "already processed");
    }

    public static CommandResult rejected(long seq, String reference, String reason) {
        return new CommandResult(Status.REJECTED, seq, reference, reason);
    }
}
