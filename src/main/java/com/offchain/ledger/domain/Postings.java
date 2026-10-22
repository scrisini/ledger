package com.offchain.ledger.domain;

import java.util.List;

/**
 * Allocation-free aggregation over a journal entry's legs. Entries have a handful of postings, so
 * nested scans over the list beat hash-map grouping (no boxing, no garbage on the hot path).
 * All sums are overflow-checked.
 */
public final class Postings {

    private Postings() {
    }

    /** True if an earlier posting (index &lt; {@code index}) has the same currency. */
    public static boolean seenCurrencyBefore(List<Posting> postings, int index, String currency) {
        for (int j = 0; j < index; j++) {
            if (postings.get(j).currency().equals(currency)) {
                return true;
            }
        }
        return false;
    }

    /** True if an earlier posting (index &lt; {@code index}) has the same account. */
    public static boolean seenAccountBefore(List<Posting> postings, int index, String accountId) {
        for (int j = 0; j < index; j++) {
            if (postings.get(j).accountId().equals(accountId)) {
                return true;
            }
        }
        return false;
    }

    /** True if an earlier posting (index &lt; {@code index}) has the same account and currency. */
    public static boolean seenLegBefore(List<Posting> postings, int index, String accountId, String currency) {
        for (int j = 0; j < index; j++) {
            Posting p = postings.get(j);
            if (p.accountId().equals(accountId) && p.currency().equals(currency)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Signed net (debits minus credits) of postings in {@code currency}, optionally restricted to one account.
     *
     * @throws ArithmeticException on overflow
     */
    public static long net(List<Posting> postings, String accountId, String currency) {
        long net = 0L;
        for (int j = 0, n = postings.size(); j < n; j++) {
            Posting p = postings.get(j);
            if (p.currency().equals(currency) && (accountId == null || p.accountId().equals(accountId))) {
                net = Math.addExact(net, p.signedAmount());
            }
        }
        return net;
    }

    /** ASCII upper-case letters and digits, 2 to 12 characters. Avoids regex on the hot path. */
    public static boolean isValidCurrency(String code) {
        int len = code.length();
        if (len < 2 || len > 12) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            char c = code.charAt(i);
            if ((c < 'A' || c > 'Z') && (c < '0' || c > '9')) {
                return false;
            }
        }
        return true;
    }
}
