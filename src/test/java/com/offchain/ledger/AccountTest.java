package com.offchain.ledger;

import com.offchain.ledger.model.Account;
import com.offchain.ledger.model.AccountType;
import com.offchain.ledger.model.Currency;
import com.offchain.ledger.model.Direction;
import com.offchain.ledger.model.Posting;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccountTest {

    private static final Currency USD = Currency.of("USD");
    private static final Currency BTC = Currency.of("BTC");
    private static final Currency EUR = Currency.of("EUR");

    @Test
    void appliesOnlyItsOwnLegsAndKeepsCurrenciesSorted() {
        Account wallet = Account.open("w", AccountType.LIABILITY, false, 1);
        List<Posting> legs = List.of(
                new Posting("w", USD, Direction.CREDIT, 500),
                new Posting("x", USD, Direction.DEBIT, 500),
                new Posting("w", BTC, Direction.CREDIT, 7),
                new Posting("w", USD, Direction.DEBIT, 200),
                new Posting("x", BTC, Direction.DEBIT, 7));

        Account after = wallet.apply(legs, 2);

        assertThat(after.currencyCount()).isEqualTo(2);
        assertThat(after.currencyAt(0)).isEqualTo(BTC);
        assertThat(after.currencyAt(1)).isEqualTo(USD);
        assertThat(after.naturalBalances()).containsExactly(Map.entry(BTC, 7L), Map.entry(USD, 300L));
        assertThat(after.naturalBalance(EUR)).isZero();
        assertThat(after.lastAppliedSeq()).isEqualTo(2);
        assertThat(wallet.currencyCount()).isZero();
    }

    @Test
    void opensNewCurrenciesInSortedPositionAndLeavesTheOriginalUnchanged() {
        Account start = Account.open("t", AccountType.ASSET, true, 1)
                .apply(List.of(new Posting("t", USD, Direction.DEBIT, 10)), 2);

        // BTC sorts before USD, EUR between them: each opens a zero balance in its sorted slot
        Account after = start.apply(List.of(
                new Posting("t", BTC, Direction.DEBIT, 3),
                new Posting("t", EUR, Direction.CREDIT, 4),
                new Posting("t", USD, Direction.DEBIT, 5)), 3);

        assertThat(after.naturalBalances())
                .containsExactly(Map.entry(BTC, 3L), Map.entry(EUR, -4L), Map.entry(USD, 15L));
        assertThat(start.naturalBalances()).containsExactly(Map.entry(USD, 10L));
        assertThat(start.lastAppliedSeq()).isEqualTo(2);
    }

    @Test
    void legsForOtherAccountsLeaveTheAccountUnchangedApartFromItsSequence() {
        Account start = Account.open("t", AccountType.ASSET, true, 1);

        Account after = start.apply(List.of(new Posting("someone-else", USD, Direction.DEBIT, 10)), 2);

        assertThat(after.currencyCount()).isZero();
        assertThat(after.lastAppliedSeq()).isEqualTo(2);
    }

    @Test
    void anAccountWithoutOverdraftCannotGoBelowZeroOnItsNormalSide() {
        Account wallet = Account.open("w", AccountType.LIABILITY, false, 1)
                .apply(List.of(new Posting("w", USD, Direction.CREDIT, 100)), 2);

        // A liability is credit-normal: debits reduce it.
        assertThat(wallet.wouldBeOverdrawnBy(USD, Direction.DEBIT.signed(100))).isFalse();
        assertThat(wallet.wouldBeOverdrawnBy(USD, Direction.DEBIT.signed(101))).isTrue();
        assertThat(wallet.wouldBeOverdrawnBy(BTC, Direction.DEBIT.signed(1))).isTrue();
        assertThat(wallet.wouldBeOverdrawnBy(USD, Direction.CREDIT.signed(1_000))).isFalse();
    }

    @Test
    void anAccountWithOverdraftIsNeverOverdrawn() {
        Account cash = Account.open("cash", AccountType.ASSET, true, 1);

        assertThat(cash.wouldBeOverdrawnBy(USD, Direction.CREDIT.signed(1_000_000))).isFalse();
    }

    @Test
    void arithmeticIsOverflowChecked() {
        Account a = Account.open("a", AccountType.ASSET, false, 1)
                .apply(List.of(new Posting("a", USD, Direction.DEBIT, Long.MAX_VALUE)), 2);

        assertThatThrownBy(() -> a.apply(List.of(new Posting("a", USD, Direction.DEBIT, 1)), 3))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> a.wouldBeOverdrawnBy(USD, 1))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> AccountType.LIABILITY.toNatural(Long.MIN_VALUE))
                .isInstanceOf(ArithmeticException.class);
    }
}
