package com.offchain.ledger.state;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.offchain.ledger.domain.Account;
import com.offchain.ledger.domain.Posting;
import com.offchain.ledger.domain.Postings;
import com.offchain.ledger.event.LedgerEvent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Materialised ledger state in Hazelcast, derived purely from journal events.
 *
 * <p>{@link #apply} is idempotent: each account remembers the sequence of the last event applied
 * to it, so replaying any range of the journal (including after a partial failure) never
 * double-counts a posting.
 */
@Component
public class LedgerState {

    public static final String ACCOUNTS_MAP = "ledger-accounts";
    public static final String TX_INDEX_MAP = "ledger-tx-index";
    public static final String META_MAP = "ledger-meta";
    private static final String LAST_APPLIED_SEQ = "lastAppliedSeq";

    private final IMap<String, Account> accounts;
    private final IMap<String, Long> txIndex;
    private final IMap<String, Long> meta;

    @Autowired
    public LedgerState(HazelcastInstance hazelcast) {
        this.accounts = hazelcast.getMap(ACCOUNTS_MAP);
        this.txIndex = hazelcast.getMap(TX_INDEX_MAP);
        this.meta = hazelcast.getMap(META_MAP);
    }

    public Optional<Account> account(String accountId) {
        return Optional.ofNullable(accounts.get(accountId));
    }

    /** Sequence at which {@code txId} was posted, if it has been. */
    public Optional<Long> postedSeq(String txId) {
        return Optional.ofNullable(txIndex.get(txId));
    }

    public long lastAppliedSeq() {
        return meta.getOrDefault(LAST_APPLIED_SEQ, 0L);
    }

    /** Applies an event; returns false if it had already been applied in full. */
    public boolean apply(LedgerEvent event) {
        boolean changed = switch (event) {
            case LedgerEvent.AccountOpened e -> {
                Account existing = accounts.get(e.accountId());
                if (existing != null) {
                    yield false;
                }
                accounts.set(e.accountId(), Account.open(e.accountId(), e.accountType(), e.allowNegative(), e.seq()));
                yield true;
            }
            case LedgerEvent.JournalPosted e -> {
                boolean any = false;
                List<Posting> postings = e.postings();
                for (int i = 0, n = postings.size(); i < n; i++) {
                    String accountId = postings.get(i).accountId();
                    if (Postings.seenAccountBefore(postings, i, accountId)) {
                        continue;
                    }
                    Account account = accounts.get(accountId);
                    if (account == null) {
                        throw new IllegalStateException("Event " + e.seq() + " references unknown account " + accountId);
                    }
                    if (account.lastAppliedSeq() >= e.seq()) {
                        continue;
                    }
                    accounts.set(accountId, account.apply(postings, e.seq()));
                    any = true;
                }
                any |= txIndex.putIfAbsent(e.txId(), e.seq()) == null;
                yield any;
            }
            case LedgerEvent.CommandRejected e -> false;
        };
        if (event.seq() > lastAppliedSeq()) {
            meta.set(LAST_APPLIED_SEQ, event.seq());
        }
        return changed;
    }

    public void reset() {
        accounts.clear();
        txIndex.clear();
        meta.clear();
    }

    /** Sum of signed balances across all accounts per currency. Each must be zero under double entry. */
    public Map<String, Long> trialBalance() {
        Map<String, Long> totals = new TreeMap<>();
        for (Account account : accounts.values()) {
            for (int i = 0; i < account.currencyCount(); i++) {
                totals.merge(account.currencyAt(i), account.signedBalanceAt(i), Math::addExact);
            }
        }
        return totals;
    }

    public int accountCount() {
        return accounts.size();
    }

}
