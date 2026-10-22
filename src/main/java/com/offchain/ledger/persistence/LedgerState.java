package com.offchain.ledger.persistence;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.offchain.ledger.model.Account;
import com.offchain.ledger.model.LedgerEvent;
import com.offchain.ledger.model.Posting;
import com.offchain.ledger.model.Postings;
import com.offchain.ledger.service.LedgerMetrics;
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
    private final LedgerMetrics metrics;

    @Autowired
    public LedgerState(HazelcastInstance hazelcast, LedgerMetrics metrics) {
        this.accounts = hazelcast.getMap(ACCOUNTS_MAP);
        this.txIndex = hazelcast.getMap(TX_INDEX_MAP);
        this.meta = hazelcast.getMap(META_MAP);
        this.metrics = metrics;
    }

    // ---- reads

    public Optional<Account> account(String accountId) {
        return Optional.ofNullable(read(accounts, accountId));
    }

    /** Sequence at which {@code txId} was posted, if it has been. */
    public Optional<Long> postedSeq(String txId) {
        return Optional.ofNullable(read(txIndex, txId));
    }

    public long lastAppliedSeq() {
        Long seq = read(meta, LAST_APPLIED_SEQ);
        return seq == null ? 0L : seq;
    }

    /** Sum of signed balances across all accounts per currency. Each must be zero under double entry. */
    public Map<String, Long> trialBalance() {
        return metrics.stateRead().time(this::sumBalancesByCurrency);
    }

    public int accountCount() {
        return metrics.stateRead().time(accounts::size);
    }

    // ---- writes

    /** Applies an event; returns false if it had already been applied in full. */
    public boolean apply(LedgerEvent event) {
        return metrics.stateWrite().time(() -> applyEvent(event));
    }

    public void reset() {
        metrics.stateWrite().time(() -> {
            accounts.clear();
            txIndex.clear();
            meta.clear();
        });
    }

    // ---- implementation

    private <V> V read(IMap<String, V> map, String key) {
        return metrics.stateRead().time(() -> map.get(key));
    }

    private boolean applyEvent(LedgerEvent event) {
        boolean changed = switch (event) {
            case LedgerEvent.AccountOpened e -> openAccount(e);
            case LedgerEvent.JournalPosted e -> postJournal(e);
            case LedgerEvent.CommandRejected e -> false;
        };
        advanceLastAppliedSeq(event.seq());
        return changed;
    }

    private boolean openAccount(LedgerEvent.AccountOpened e) {
        if (accounts.containsKey(e.accountId())) {
            return false;
        }
        accounts.set(e.accountId(), Account.open(e.accountId(), e.accountType(), e.allowNegative(), e.seq()));
        return true;
    }

    /** Updates each account the entry touches once, skipping accounts that already have it. */
    private boolean postJournal(LedgerEvent.JournalPosted e) {
        boolean changed = false;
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
            if (account.lastAppliedSeq() < e.seq()) {
                accounts.set(accountId, account.apply(postings, e.seq()));
                changed = true;
            }
        }
        boolean newTx = txIndex.putIfAbsent(e.txId(), e.seq()) == null;
        return changed || newTx;
    }

    private void advanceLastAppliedSeq(long seq) {
        Long last = meta.get(LAST_APPLIED_SEQ);
        if (last == null || seq > last) {
            meta.set(LAST_APPLIED_SEQ, seq);
        }
    }

    private Map<String, Long> sumBalancesByCurrency() {
        Map<String, Long> totals = new TreeMap<>();
        for (Account account : accounts.values()) {
            for (int i = 0; i < account.currencyCount(); i++) {
                totals.merge(account.currencyAt(i), account.signedBalanceAt(i), Math::addExact);
            }
        }
        return totals;
    }
}
