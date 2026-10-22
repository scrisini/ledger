package com.offchain.ledger;

import com.offchain.ledger.model.Currency;
import com.offchain.ledger.model.CurrencyType;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class CurrencyTest {

    @Test
    void acceptsIsoCodesAndTokens() {
        assertThat(Currency.of("USD").code()).isEqualTo("USD");
        assertThat(Currency.of("USDC")).hasToString("USDC");
        assertThat(Currency.of("EUR")).isEqualTo(Currency.of("EUR"));
    }

    @Test
    void rejectsInvalidCodes() {
        for (String code : new String[]{"usd", "U", "US-D", "", "ABCDEFGHIJKLM"}) {
            assertThatIllegalArgumentException().isThrownBy(() -> Currency.of(code))
                    .withMessageContaining("invalid currency code '" + code + "'");
        }
        assertThatIllegalArgumentException().isThrownBy(() -> Currency.of(null));
    }

    @Test
    void isoCurrenciesInCirculationAreFiat() {
        for (String code : new String[]{"USD", "EUR", "JPY", "GBP", "XAF", "XCD"}) {
            assertThat(Currency.of(code).type()).as(code).isEqualTo(CurrencyType.FIAT);
            assertThat(Currency.of(code).isFiat()).as(code).isTrue();
        }
    }

    @Test
    void cryptoAssetsTokensAndNonMoneyIsoUnitsAreNonFiat() {
        // crypto-assets and tokens aren't in ISO 4217; metals, SDR, test and "no currency" codes
        // are, but without a minor unit
        for (String code : new String[]{"BTC", "ETH", "USDC", "XAU", "XAG", "XDR", "XTS", "XXX"}) {
            assertThat(Currency.of(code).type()).as(code).isEqualTo(CurrencyType.NON_FIAT);
            assertThat(Currency.of(code).isFiat()).as(code).isFalse();
        }
    }

    @Test
    void ordersByCode() {
        assertThat(Currency.of("BTC")).isLessThan(Currency.of("EUR"));
    }
}
