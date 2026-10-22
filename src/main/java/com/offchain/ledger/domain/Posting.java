package com.offchain.ledger.domain;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.io.Serializable;

/**
 * One leg of a journal entry. Amounts are in currency minor units (e.g. cents) to avoid
 * floating point error; currency is an ISO-4217 or token code such as USD, EUR, BTC, USDC.
 */
@Serdeable
public record Posting(
        @NotBlank String accountId,
        @NotBlank String currency,
        @NotNull Direction direction,
        @Positive long amount) implements Serializable {

    public long signedAmount() {
        return direction.signed(amount);
    }
}
