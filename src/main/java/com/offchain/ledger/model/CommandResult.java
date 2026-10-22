package com.offchain.ledger.model;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

/**
 * @param rejection set only when {@code status} is {@link Status#REJECTED}
 */
@Serdeable
public record CommandResult(Status status, long seq, String reference, @Nullable String message,
                            @Nullable Rejection rejection) {

    public enum Status {
        ACCEPTED,
        /** The txId was already posted; the original sequence is returned and nothing is re-applied. */
        DUPLICATE,
        REJECTED
    }

    public static CommandResult accepted(long seq, String reference) {
        return new CommandResult(Status.ACCEPTED, seq, reference, null, null);
    }

    public static CommandResult accepted(long seq, String reference, String message) {
        return new CommandResult(Status.ACCEPTED, seq, reference, message, null);
    }

    public static CommandResult duplicate(long seq, String reference) {
        return new CommandResult(Status.DUPLICATE, seq, reference, "already processed", null);
    }

    public static CommandResult rejected(long seq, String reference, Rejection rejection, String reason) {
        return new CommandResult(Status.REJECTED, seq, reference, reason, rejection);
    }
}
