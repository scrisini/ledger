package com.offchain.ledger.event;

import com.offchain.ledger.domain.AccountType;
import com.offchain.ledger.domain.Posting;

import java.util.List;

/**
 * Facts recorded in the journal. Every event carries a gap-free, monotonically increasing
 * {@code seq} assigned by the single-writer processor; state application is keyed on it.
 */
public sealed interface LedgerEvent {

    long seq();

    long timestampMillis();

    String type();

    record AccountOpened(long seq, long timestampMillis, String accountId, AccountType accountType,
                         boolean allowNegative) implements LedgerEvent {
        @Override
        public String type() {
            return "AccountOpened";
        }
    }

    record JournalPosted(long seq, long timestampMillis, String txId, String description,
                         List<Posting> postings) implements LedgerEvent {
        public JournalPosted {
            postings = List.copyOf(postings);
        }

        @Override
        public String type() {
            return "JournalPosted";
        }
    }

    /** Audit record of a command that failed validation. Has no effect on balances. */
    record CommandRejected(long seq, long timestampMillis, String reference, String reason) implements LedgerEvent {
        @Override
        public String type() {
            return "CommandRejected";
        }
    }
}
