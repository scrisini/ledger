package com.offchain.ledger.service;

/** The ledger can't take the command right now: ring buffer full or the command timed out. */
public class LedgerUnavailableException extends RuntimeException {

    public LedgerUnavailableException(String message) {
        super(message);
    }

    public LedgerUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
