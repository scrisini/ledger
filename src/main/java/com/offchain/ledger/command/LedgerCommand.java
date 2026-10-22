package com.offchain.ledger.command;

import com.offchain.ledger.domain.AccountType;
import com.offchain.ledger.domain.Posting;

import java.util.List;

/** Requests submitted to the ledger engine. Commands are validated; events are what gets journaled. */
public sealed interface LedgerCommand {

    record OpenAccount(String accountId, AccountType type, boolean allowNegative) implements LedgerCommand {
    }

    record PostJournal(String txId, String description, List<Posting> postings) implements LedgerCommand {
        public PostJournal {
            postings = List.copyOf(postings);
        }
    }

    /**
     * Re-applies journaled events from {@code fromSeq}. With {@code resetState} the Hazelcast
     * state is cleared first so it is rebuilt entirely from the journal.
     */
    record Replay(long fromSeq, boolean resetState) implements LedgerCommand {
    }
}
