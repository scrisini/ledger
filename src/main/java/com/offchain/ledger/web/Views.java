package com.offchain.ledger.web;

import com.offchain.ledger.model.Account;
import com.offchain.ledger.model.AccountType;
import com.offchain.ledger.model.Currency;
import com.offchain.ledger.model.Posting;
import com.offchain.ledger.model.LedgerEvent;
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
            return new AccountView(a.accountId(), a.type(), a.allowNegative(), byCode(a.naturalBalances()), a.lastAppliedSeq());
        }
    }

    @Serdeable
    public record TrialBalance(boolean balanced, Map<String, Long> netByCurrency, int accounts, long lastAppliedSeq) {
        static TrialBalance of(Map<Currency, Long> netByCurrency, int accounts, long lastAppliedSeq) {
            boolean balanced = netByCurrency.values().stream().allMatch(net -> net == 0L);
            return new TrialBalance(balanced, byCode(netByCurrency), accounts, lastAppliedSeq);
        }
    }

    /** JSON object keys are strings, so maps keyed by currency are shown by code. */
    private static Map<String, Long> byCode(Map<Currency, Long> byCurrency) {
        Map<String, Long> byCode = new TreeMap<>();
        byCurrency.forEach((currency, amount) -> byCode.put(currency.code(), amount));
        return byCode;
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
