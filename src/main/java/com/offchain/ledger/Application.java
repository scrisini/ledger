package com.offchain.ledger;

import io.micronaut.runtime.Micronaut;

public class Application {

    public static void main(String[] args) {
        // The startup banner is plain text on stdout; leave it out when every line must be JSON.
        boolean jsonLogs = "json".equalsIgnoreCase(System.getenv("LEDGER_LOG_FORMAT"));
        Micronaut.build(args).mainClass(Application.class).banner(!jsonLogs).start();
    }
}
