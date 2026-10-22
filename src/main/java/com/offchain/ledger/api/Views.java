package com.offchain.ledger.api;

import com.offchain.ledger.domain.Account;
import com.offchain.ledger.domain.AccountType;
import com.offchain.ledger.domain.Posting;
import com.offchain.ledger.event.LedgerEvent;
import io.micronaut.serde.annotation.Serdeable;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class Views {

    private Views() {
    }

    /** Balances are shown on the account's natural side (positive = normal balance). */
    @Serdeable
    public record AccountView(String accountId, AccountType type, boolean allowNegative,
                              Map<String, Long> balances, long lastAppliedSeq) {
        static AccountView of(Account a) {
            return new AccountView(a.accountId(), a.type(), a.allowNegative(), new TreeMap<>(a.naturalBalances()), a.lastAppliedSeq());
        }
    }

    @Serdeable
    public record TrialBalance(boolean balanced, Map<String, Long> netByCurrency, int accounts, long lastAppliedSeq) {
    }

    @Serdeable
    public record EventView(long seq, long timestampMillis, String type, String reference,
                            Map<String, Object> details, List<Posting> postings) {
        static EventView of(LedgerEvent event) {
            return switch (event) {
                case LedgerEvent.AccountOpened e -> new EventView(e.seq(), e.timestampMillis(), e.type(), e.accountId(),
                        Map.of("accountType", e.accountType().name(), "allowNegative", e.allowNegative()), List.of());
                case LedgerEvent.JournalPosted e -> new EventView(e.seq(), e.timestampMillis(), e.type(), e.txId(),
                        Map.of("description", e.description()), e.postings());
                case LedgerEvent.CommandRejected e -> new EventView(e.seq(), e.timestampMillis(), e.type(), e.reference(),
                        Map.of("reason", e.reason()), List.of());
            };
        }
    }
}
