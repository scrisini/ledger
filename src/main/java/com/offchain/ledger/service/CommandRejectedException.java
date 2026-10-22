package com.offchain.ledger.service;

import com.offchain.ledger.model.CommandResult;
import lombok.Getter;

/** A command failed validation. It has still been journaled, as a CommandRejected event. */
@Getter
public class CommandRejectedException extends RuntimeException {

    private final transient CommandResult result;

    public CommandRejectedException(CommandResult result) {
        super(result.message());
        this.result = result;
    }
}
