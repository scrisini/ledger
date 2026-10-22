package com.offchain.ledger.domain;

/**
 * Account classification. Determines the normal balance side: debit-normal accounts
 * increase with debits, credit-normal accounts increase with credits.
 */
public enum AccountType {
    ASSET(Direction.DEBIT),
    EXPENSE(Direction.DEBIT),
    LIABILITY(Direction.CREDIT),
    EQUITY(Direction.CREDIT),
    INCOME(Direction.CREDIT);

    private final Direction normalSide;

    AccountType(Direction normalSide) {
        this.normalSide = normalSide;
    }

    public Direction normalSide() {
        return normalSide;
    }

    /**
     * Converts a signed ledger balance (debits minus credits) to the account's natural balance.
     *
     * @throws ArithmeticException for {@code Long.MIN_VALUE}, which has no positive counterpart
     */
    public long toNatural(long signedBalance) {
        return normalSide == Direction.DEBIT ? signedBalance : Math.negateExact(signedBalance);
    }
}
