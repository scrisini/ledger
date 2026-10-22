package com.offchain.ledger.domain;

public enum Direction {
    DEBIT,
    CREDIT;

    /** Signed effect on a balance stored as debits minus credits. */
    public long signed(long amount) {
        return this == DEBIT ? amount : -amount;
    }
}
