package com.offchain.ledger;

import com.offchain.ledger.model.Currency;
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
    void ordersByCode() {
        assertThat(Currency.of("BTC")).isLessThan(Currency.of("EUR"));
    }
}
