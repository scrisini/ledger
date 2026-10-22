package com.offchain.ledger.api;

import com.offchain.ledger.command.CommandResult;
import com.offchain.ledger.command.LedgerCommand;
import com.offchain.ledger.engine.LedgerEngine;
import com.offchain.ledger.state.LedgerState;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.PathVariable;
import jakarta.validation.Valid;

import java.util.concurrent.CompletableFuture;

@Controller("/accounts")
public class AccountController {

    private final LedgerEngine engine;
    private final LedgerState state;

    public AccountController(LedgerEngine engine, LedgerState state) {
        this.engine = engine;
        this.state = state;
    }

    @Post
    public CompletableFuture<HttpResponse<CommandResult>> open(@Valid @Body Requests.OpenAccount request) {
        return engine.submit(new LedgerCommand.OpenAccount(request.accountId(), request.type(), request.allowNegative()))
                .thenApply(Responses::of);
    }

    @Get("/{accountId}")
    public HttpResponse<Views.AccountView> get(@PathVariable String accountId) {
        return state.account(accountId)
                .map(a -> HttpResponse.ok(Views.AccountView.of(a)))
                .orElseGet(HttpResponse::notFound);
    }
}
