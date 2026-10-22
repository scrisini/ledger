package com.offchain.ledger.model;

/** What kind of value a {@link Currency} represents. */
public enum CurrencyType {

    /** Government-issued money in circulation, listed in ISO 4217 with a minor unit: USD, EUR, JPY. */
    FIAT,

    /**
     * Anything else the ledger holds: crypto-assets and tokens (BTC, ETH, USDC), and ISO 4217
     * units that aren't money in circulation, such as gold (XAU) or Special Drawing Rights (XDR).
     */
    NON_FIAT
}
