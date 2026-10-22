package com.offchain.ledger.domain;

import java.io.Serial;
import java.io.Serializable;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Immutable account state held in Hazelcast.
 *
 * <p>Balances are primitive {@code long} minor units in parallel arrays sorted by currency code, so
 * lookups are a binary search and arithmetic never boxes. They are stored signed (debits minus
 * credits) and all arithmetic is overflow-checked. {@code lastAppliedSeq} is the sequence of the
 * last journal event applied to this account and makes re-application of events idempotent.
 */
public final class Account implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;
    private static final String[] NO_CURRENCIES = new String[0];
    private static final long[] NO_BALANCES = new long[0];

    private final String accountId;
    private final AccountType type;
    private final boolean allowNegative;
    private final String[] currencies;
    private final long[] balances;
    private final long lastAppliedSeq;

    private Account(String accountId, AccountType type, boolean allowNegative,
                    String[] currencies, long[] balances, long lastAppliedSeq) {
        this.accountId = accountId;
        this.type = type;
        this.allowNegative = allowNegative;
        this.currencies = currencies;
        this.balances = balances;
        this.lastAppliedSeq = lastAppliedSeq;
    }

    public static Account open(String accountId, AccountType type, boolean allowNegative, long seq) {
        return new Account(accountId, type, allowNegative, NO_CURRENCIES, NO_BALANCES, seq);
    }

    public String accountId() {
        return accountId;
    }

    public AccountType type() {
        return type;
    }

    public boolean allowNegative() {
        return allowNegative;
    }

    public long lastAppliedSeq() {
        return lastAppliedSeq;
    }

    public int currencyCount() {
        return currencies.length;
    }

    public String currencyAt(int index) {
        return currencies[index];
    }

    public long signedBalanceAt(int index) {
        return balances[index];
    }

    public long signedBalance(String currency) {
        int i = Arrays.binarySearch(currencies, currency);
        return i >= 0 ? balances[i] : 0L;
    }

    public long naturalBalance(String currency) {
        return type.toNatural(signedBalance(currency));
    }

    /**
     * Returns a new account with this account's legs of {@code postings} applied.
     *
     * @throws ArithmeticException if a balance would overflow
     */
    public Account apply(List<Posting> postings, long seq) {
        String[] nextCurrencies = currencies;
        long[] nextBalances = balances.clone();
        for (int p = 0, n = postings.size(); p < n; p++) {
            Posting posting = postings.get(p);
            if (!posting.accountId().equals(accountId)) {
                continue;
            }
            int i = Arrays.binarySearch(nextCurrencies, posting.currency());
            if (i < 0) {
                i = -i - 1;
                nextCurrencies = insert(nextCurrencies, i, posting.currency());
                nextBalances = insert(nextBalances, i);
            }
            nextBalances[i] = Math.addExact(nextBalances[i], posting.signedAmount());
        }
        return new Account(accountId, type, allowNegative, nextCurrencies, nextBalances, seq);
    }

    /** Natural-side balances for presentation; not used on the processing path. */
    public Map<String, Long> naturalBalances() {
        Map<String, Long> natural = new TreeMap<>();
        for (int i = 0; i < currencies.length; i++) {
            natural.put(currencies[i], type.toNatural(balances[i]));
        }
        return natural;
    }

    private static String[] insert(String[] source, int index, String value) {
        String[] target = new String[source.length + 1];
        System.arraycopy(source, 0, target, 0, index);
        target[index] = value;
        System.arraycopy(source, index, target, index + 1, source.length - index);
        return target;
    }

    private static long[] insert(long[] source, int index) {
        long[] target = new long[source.length + 1];
        System.arraycopy(source, 0, target, 0, index);
        System.arraycopy(source, index, target, index + 1, source.length - index);
        return target;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Account a
                && lastAppliedSeq == a.lastAppliedSeq
                && allowNegative == a.allowNegative
                && type == a.type
                && accountId.equals(a.accountId)
                && Arrays.equals(currencies, a.currencies)
                && Arrays.equals(balances, a.balances);
    }

    @Override
    public int hashCode() {
        int h = accountId.hashCode();
        h = 31 * h + Arrays.hashCode(balances);
        return 31 * h + Long.hashCode(lastAppliedSeq);
    }

    @Override
    public String toString() {
        return "Account[" + accountId + ", " + type + ", seq=" + lastAppliedSeq + ", " + naturalBalances() + "]";
    }
}
