package com.offchain.ledger;

import com.offchain.ledger.model.Currency;
import com.offchain.ledger.model.Direction;
import com.offchain.ledger.model.JournalEntry;
import com.offchain.ledger.model.Posting;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JournalEntryTest {

    private static final Currency USD = Currency.of("USD");
    private static final Currency EUR = Currency.of("EUR");

    /** Alice sells 100.00 USD to the bank for 92.00 EUR. */
    private final JournalEntry fxTrade = new JournalEntry(List.of(
            new Posting("alice", USD, Direction.DEBIT, 100_00),
            new Posting("bank", USD, Direction.CREDIT, 100_00),
            new Posting("bank", EUR, Direction.DEBIT, 92_00),
            new Posting("alice", EUR, Direction.CREDIT, 92_00)));

    @Test
    void listsCurrenciesAndAccountsOnceEachInOrderOfAppearance() {
        assertThat(fxTrade.currencies()).containsExactly(USD, EUR);
        assertThat(fxTrade.accounts()).containsExactly("alice", "bank");
        assertThat(fxTrade.currenciesPostedTo("bank")).containsExactly(USD, EUR);
    }

    @Test
    void totalsDebitsAndCreditsPerCurrency() {
        assertThat(fxTrade.totalDebits(USD)).isEqualTo(100_00);
        assertThat(fxTrade.totalCredits(USD)).isEqualTo(100_00);
        assertThat(fxTrade.totalDebits(EUR)).isEqualTo(fxTrade.totalCredits(EUR));
    }

    @Test
    void netChangeIsDebitsMinusCreditsForOneAccount() {
        assertThat(fxTrade.netChange("alice", USD)).isEqualTo(100_00);
        assertThat(fxTrade.netChange("alice", EUR)).isEqualTo(-92_00);
        assertThat(fxTrade.netChange("carol", USD)).isZero();
    }

    @Test
    void totalsAreOverflowChecked() {
        JournalEntry huge = new JournalEntry(List.of(
                new Posting("a", USD, Direction.DEBIT, Long.MAX_VALUE),
                new Posting("b", USD, Direction.DEBIT, 1)));

        assertThatThrownBy(() -> huge.totalDebits(USD)).isInstanceOf(ArithmeticException.class);
    }
}
