package com.offchain.ledger.api;

import com.offchain.ledger.engine.LedgerEngine;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.server.exceptions.ExceptionHandler;
import jakarta.inject.Singleton;

@Singleton
public class EngineBusyHandler implements ExceptionHandler<LedgerEngine.EngineBusyException, HttpResponse<String>> {

    @Override
    public HttpResponse<String> handle(HttpRequest request, LedgerEngine.EngineBusyException exception) {
        return HttpResponse.<String>status(HttpStatus.SERVICE_UNAVAILABLE).body(exception.getMessage());
    }
}
