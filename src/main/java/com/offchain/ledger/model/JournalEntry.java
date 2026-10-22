package com.offchain.ledger.model;

import java.util.ArrayList;
import java.util.List;

/**
 * One journal entry: two or more legs (postings) that move value between accounts. Answers the
 * questions an accountant asks of an entry: which currencies and accounts it touches, its total
 * debits and credits, and its net effect on each account.
 *
 * <p>Amounts are whole minor units. Every sum is overflow-checked and throws
 * {@link ArithmeticException} rather than wrap around to a wrong number.
 */
public record JournalEntry(List<Posting> legs) {

    public JournalEntry {
        legs = List.copyOf(legs);
    }

    /** The currencies the entry posts in, in the order they first appear. */
    public List<Currency> currencies() {
        List<Currency> currencies = new ArrayList<>();
        for (Posting leg : legs) {
            addIfAbsent(currencies, leg.currency());
        }
        return currencies;
    }

    /** The accounts the entry posts to, in the order they first appear. */
    public List<String> accounts() {
        List<String> accounts = new ArrayList<>();
        for (Posting leg : legs) {
            addIfAbsent(accounts, leg.accountId());
        }
        return accounts;
    }

    /** The currencies in which the entry posts to {@code accountId}. */
    public List<Currency> currenciesPostedTo(String accountId) {
        List<Currency> currencies = new ArrayList<>();
        for (Posting leg : legs) {
            if (leg.accountId().equals(accountId)) {
                addIfAbsent(currencies, leg.currency());
            }
        }
        return currencies;
    }

    public long totalDebits(Currency currency) {
        return total(currency, Direction.DEBIT);
    }

    public long totalCredits(Currency currency) {
        return total(currency, Direction.CREDIT);
    }

    /** The entry's effect on one account in one currency, as debits minus credits. */
    public long netChange(String accountId, Currency currency) {
        long net = 0L;
        for (Posting leg : legs) {
            if (leg.accountId().equals(accountId) && leg.currency().equals(currency)) {
                net = Math.addExact(net, leg.signedAmount());
            }
        }
        return net;
    }

    private long total(Currency currency, Direction side) {
        long total = 0L;
        for (Posting leg : legs) {
            if (leg.currency().equals(currency) && leg.direction() == side) {
                total = Math.addExact(total, leg.amount());
            }
        }
        return total;
    }

    private static <T> void addIfAbsent(List<T> list, T value) {
        if (!list.contains(value)) {
            list.add(value);
        }
    }
}
