package com.offchain.ledger.web;

import com.offchain.ledger.model.CommandResult;
import com.offchain.ledger.model.LedgerCommand;
import com.offchain.ledger.persistence.LedgerState;
import com.offchain.ledger.service.AccountNotFoundException;
import com.offchain.ledger.service.LedgerEngine;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import jakarta.validation.Valid;

import java.util.concurrent.CompletableFuture;

@Controller("/api/v1/accounts")
public class AccountController {

    private final LedgerEngine engine;
    private final LedgerState state;

    public AccountController(LedgerEngine engine, LedgerState state) {
        this.engine = engine;
        this.state = state;
    }

    @Post
    public CompletableFuture<HttpResponse<CommandResult>> open(@Valid @Body Requests.OpenAccount request) {
        return engine.execute(new LedgerCommand.OpenAccount(request.accountId(), request.type(), request.allowNegative()))
                .thenApply(Responses::of);
    }

    /** Hazelcast reads block, so they run on a virtual thread rather than the event loop. */
    @Get("/{accountId}")
    @ExecuteOn(TaskExecutors.BLOCKING)
    public Views.AccountView get(@PathVariable String accountId) {
        return state.account(accountId)
                .map(Views.AccountView::of)
                .orElseThrow(() -> new AccountNotFoundException(accountId));
    }
}
