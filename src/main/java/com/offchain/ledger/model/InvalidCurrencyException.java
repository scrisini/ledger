package com.offchain.ledger.model;

/** A currency code that isn't 2 to 12 upper-case letters or digits. Its message is safe to show to clients. */
public class InvalidCurrencyException extends IllegalArgumentException {

    public InvalidCurrencyException(String code) {
        super("invalid currency code '" + code + "': expected 2 to 12 upper-case letters or digits, such as USD or USDC");
    }
}
