package com.offchain.ledger.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import io.micronaut.serde.annotation.Serdeable;

import java.io.Serial;
import java.io.Serializable;

/**
 * A currency or token the ledger keeps balances in: an ISO 4217 code such as {@code USD} or
 * {@code EUR}, or a token such as {@code BTC} or {@code USDC}.
 *
 * <p>A {@code Currency} is always valid: 2 to 12 upper-case letters or digits. An invalid code is
 * rejected when it is created, usually while the request body is read, so it never reaches the
 * ledger. In JSON, in the journal and in Hazelcast it is stored as its plain code, e.g. {@code "USD"}.
 *
 * <p>The ledger doesn't need a currency's decimal places: amounts are whole minor units (cents,
 * satoshis), and what one unit means is up to the caller.
 */
@Serdeable
public record Currency(String code) implements Comparable<Currency>, Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public Currency {
        if (!isValidCode(code)) {
            throw new InvalidCurrencyException(code);
        }
    }

    @JsonCreator
    public static Currency of(String code) {
        return new Currency(code);
    }

    @JsonValue
    @Override
    public String code() {
        return code;
    }

    @Override
    public int compareTo(Currency other) {
        return code.compareTo(other.code);
    }

    @Override
    public String toString() {
        return code;
    }

    private static boolean isValidCode(String code) {
        if (code == null || code.length() < 2 || code.length() > 12) {
            return false;
        }
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            boolean upperCaseLetter = c >= 'A' && c <= 'Z';
            boolean digit = c >= '0' && c <= '9';
            if (!upperCaseLetter && !digit) {
                return false;
            }
        }
        return true;
    }
}
