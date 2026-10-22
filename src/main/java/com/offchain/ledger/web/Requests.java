package com.offchain.ledger.web;

import com.offchain.ledger.model.AccountType;
import com.offchain.ledger.model.Currency;
import com.offchain.ledger.model.Posting;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.util.List;

public final class Requests {

    private Requests() {
    }

    @Serdeable
    public record OpenAccount(@NotBlank String accountId, @NotNull AccountType type, boolean allowNegative) {
    }

    /** A full journal entry with any number of legs across any currencies. */
    @Serdeable
    public record JournalEntry(@NotBlank String txId, @Nullable String description,
                               @NotEmpty List<@Valid Posting> postings) {
    }

    /** Convenience for the common two-leg case: debit one account, credit another. */
    @Serdeable
    public record Transfer(@NotBlank String txId, @NotBlank String debitAccount, @NotBlank String creditAccount,
                           @NotNull Currency currency, @Positive long amount, @Nullable String description) {
    }
}
