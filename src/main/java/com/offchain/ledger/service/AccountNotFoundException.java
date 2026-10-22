package com.offchain.ledger.service;

public class AccountNotFoundException extends RuntimeException {

    public AccountNotFoundException(String accountId) {
        super("account " + accountId + " does not exist");
    }
}
