package com.offchain.ledger.model;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.io.Serializable;

/**
 * One leg of a journal entry: a debit or credit of {@code amount} minor units (e.g. cents) of
 * {@code currency} to one account. Whole units avoid floating-point error.
 */
@Serdeable
public record Posting(
        @NotBlank String accountId,
        @NotNull Currency currency,
        @NotNull Direction direction,
        @Positive long amount) implements Serializable {

    public long signedAmount() {
        return direction.signed(amount);
    }
}
