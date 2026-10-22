package com.offchain.ledger;

import com.offchain.ledger.domain.Account;
import com.offchain.ledger.domain.AccountType;
import com.offchain.ledger.domain.Direction;
import com.offchain.ledger.domain.Posting;
import com.offchain.ledger.domain.Postings;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccountTest {

    @Test
    void appliesOnlyItsOwnLegsAndKeepsCurrenciesSorted() {
        Account wallet = Account.open("w", AccountType.LIABILITY, false, 1);
        List<Posting> postings = List.of(
                new Posting("w", "USD", Direction.CREDIT, 500),
                new Posting("x", "USD", Direction.DEBIT, 500),
                new Posting("w", "BTC", Direction.CREDIT, 7),
                new Posting("w", "USD", Direction.DEBIT, 200),
                new Posting("x", "BTC", Direction.DEBIT, 7));

        Account after = wallet.apply(postings, 2);

        assertThat(after.currencyCount()).isEqualTo(2);
        assertThat(after.currencyAt(0)).isEqualTo("BTC");
        assertThat(after.currencyAt(1)).isEqualTo("USD");
        assertThat(after.naturalBalance("USD")).isEqualTo(300);
        assertThat(after.naturalBalance("BTC")).isEqualTo(7);
        assertThat(after.naturalBalance("EUR")).isZero();
        assertThat(after.lastAppliedSeq()).isEqualTo(2);
        assertThat(wallet.currencyCount()).isZero();
    }

    @Test
    void arithmeticIsOverflowChecked() {
        Account a = Account.open("a", AccountType.ASSET, true, 1)
                .apply(List.of(new Posting("a", "USD", Direction.DEBIT, Long.MAX_VALUE)), 2);

        assertThatThrownBy(() -> a.apply(List.of(new Posting("a", "USD", Direction.DEBIT, 1)), 3))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> AccountType.LIABILITY.toNatural(Long.MIN_VALUE))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> Postings.net(List.of(
                new Posting("a", "USD", Direction.DEBIT, Long.MAX_VALUE),
                new Posting("b", "USD", Direction.DEBIT, 1)), null, "USD"))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void currencyCodeValidation() {
        assertThat(Postings.isValidCurrency("USD")).isTrue();
        assertThat(Postings.isValidCurrency("USDC")).isTrue();
        assertThat(Postings.isValidCurrency("usd")).isFalse();
        assertThat(Postings.isValidCurrency("U")).isFalse();
        assertThat(Postings.isValidCurrency("US-D")).isFalse();
    }
}
