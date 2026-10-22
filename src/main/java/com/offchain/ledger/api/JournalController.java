package com.offchain.ledger.api;

import com.offchain.ledger.command.CommandResult;
import com.offchain.ledger.command.LedgerCommand;
import com.offchain.ledger.domain.Direction;
import com.offchain.ledger.domain.Posting;
import com.offchain.ledger.engine.LedgerEngine;
import com.offchain.ledger.state.LedgerState;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import jakarta.validation.Valid;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Controller("/ledger")
public class JournalController {

    private final LedgerEngine engine;
    private final LedgerState state;

    public JournalController(LedgerEngine engine, LedgerState state) {
        this.engine = engine;
        this.state = state;
    }

    @Post("/journal-entries")
    public CompletableFuture<HttpResponse<CommandResult>> post(@Valid @Body Requests.JournalEntry request) {
        return engine.submit(new LedgerCommand.PostJournal(request.txId(), request.description(), request.postings()))
                .thenApply(Responses::of);
    }

    @Post("/transfers")
    public CompletableFuture<HttpResponse<CommandResult>> transfer(@Valid @Body Requests.Transfer request) {
        List<Posting> postings = List.of(
                new Posting(request.debitAccount(), request.currency(), Direction.DEBIT, request.amount()),
                new Posting(request.creditAccount(), request.currency(), Direction.CREDIT, request.amount()));
        return engine.submit(new LedgerCommand.PostJournal(request.txId(), request.description(), postings))
                .thenApply(Responses::of);
    }

    @Get("/trial-balance")
    public Views.TrialBalance trialBalance() {
        Map<String, Long> net = state.trialBalance();
        boolean balanced = net.values().stream().allMatch(v -> v == 0L);
        return new Views.TrialBalance(balanced, net, state.accountCount(), state.lastAppliedSeq());
    }
}
