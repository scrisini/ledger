package com.offchain.ledger.model;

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
 * lookups are a binary search and arithmetic never boxes. Codes are stored as plain strings, which
 * keeps the Hazelcast format independent of {@link Currency}. Balances are stored signed (debits minus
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

    public Currency currencyAt(int index) {
        return Currency.of(currencies[index]);
    }

    public long signedBalanceAt(int index) {
        return balances[index];
    }

    /** Balance in {@code currency} as debits minus credits; 0 if the account has never held it. */
    public long signedBalance(Currency currency) {
        int i = Arrays.binarySearch(currencies, currency.code());
        return i >= 0 ? balances[i] : 0L;
    }

    /** Balance in {@code currency} on the account's normal side: positive is the usual state. */
    public long naturalBalance(Currency currency) {
        return type.toNatural(signedBalance(currency));
    }

    /**
     * Whether applying {@code netChange} (debits minus credits) in {@code currency} would take the
     * account below zero on its normal side. Always false for accounts that allow a negative balance.
     *
     * @throws ArithmeticException if the new balance would overflow
     */
    public boolean wouldBeOverdrawnBy(Currency currency, long netChange) {
        if (allowNegative) {
            return false;
        }
        long balanceAfter = Math.addExact(signedBalance(currency), netChange);
        return type.toNatural(balanceAfter) < 0L;
    }

    /**
     * Returns a new account with the entry's legs for this account added to its balances, and
     * {@code seq} as the last event applied. Legs for other accounts are ignored. A currency the
     * account has never held starts from a zero balance.
     *
     * @throws ArithmeticException if a balance would overflow
     */
    public Account apply(List<Posting> legs, long seq) {
        WorkingBalances working = new WorkingBalances(currencies, balances);
        for (Posting leg : legs) {
            if (leg.postsTo(accountId)) {
                working.post(leg.currency(), leg.signedAmount());
            }
        }
        return new Account(accountId, type, allowNegative, working.currencies(), working.balances(), seq);
    }

    /** Natural-side balances for presentation; not used on the processing path. */
    public Map<Currency, Long> naturalBalances() {
        Map<Currency, Long> natural = new TreeMap<>();
        for (int i = 0; i < currencies.length; i++) {
            natural.put(Currency.of(currencies[i]), type.toNatural(balances[i]));
        }
        return natural;
    }

    /**
     * A working copy of an account's balances, kept sorted by currency code, that postings are added
     * to before a new immutable {@link Account} is made from it. The account's own arrays are never
     * changed.
     */
    private static final class WorkingBalances {

        private String[] currencies;
        private long[] balances;

        WorkingBalances(String[] currencies, long[] balances) {
            this.currencies = currencies;
            this.balances = balances.clone();
        }

        /** Adds a signed amount (debits minus credits) to the balance in {@code currency}. */
        void post(Currency currency, long signedAmount) {
            int slot = balanceSlotFor(currency.code());
            balances[slot] = Math.addExact(balances[slot], signedAmount);
        }

        /** Where the currency's balance is kept, opening a zero balance if the account has none yet. */
        private int balanceSlotFor(String code) {
            int slot = Arrays.binarySearch(currencies, code);
            if (slot >= 0) {
                return slot;
            }
            int insertionPoint = -slot - 1;
            openZeroBalance(insertionPoint, code);
            return insertionPoint;
        }

        /** Inserts a zero balance at {@code slot}, keeping the currencies sorted. */
        private void openZeroBalance(int slot, String code) {
            currencies = insert(currencies, slot, code);
            balances = insert(balances, slot);
        }

        String[] currencies() {
            return currencies;
        }

        long[] balances() {
            return balances;
        }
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
