package com.offchain.ledger.web;

import com.offchain.ledger.model.CommandResult;
import com.offchain.ledger.model.LedgerCommand;
import com.offchain.ledger.model.Direction;
import com.offchain.ledger.model.Posting;
import com.offchain.ledger.service.LedgerEngine;
import com.offchain.ledger.persistence.LedgerState;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import jakarta.validation.Valid;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Controller("/api/v1")
public class JournalController {

    private final LedgerEngine engine;
    private final LedgerState state;

    public JournalController(LedgerEngine engine, LedgerState state) {
        this.engine = engine;
        this.state = state;
    }

    @Post("/journal-entries")
    public CompletableFuture<HttpResponse<CommandResult>> post(@Valid @Body Requests.JournalEntry request) {
        return engine.execute(new LedgerCommand.PostJournal(request.txId(), request.description(), request.postings()))
                .thenApply(Responses::of);
    }

    @Post("/transfers")
    public CompletableFuture<HttpResponse<CommandResult>> transfer(@Valid @Body Requests.Transfer request) {
        List<Posting> postings = List.of(
                new Posting(request.debitAccount(), request.currency(), Direction.DEBIT, request.amount()),
                new Posting(request.creditAccount(), request.currency(), Direction.CREDIT, request.amount()));
        return engine.execute(new LedgerCommand.PostJournal(request.txId(), request.description(), postings))
                .thenApply(Responses::of);
    }

    @Get("/trial-balance")
    @ExecuteOn(TaskExecutors.BLOCKING)
    public Views.TrialBalance trialBalance() {
        Map<String, Long> net = state.trialBalance();
        boolean balanced = net.values().stream().allMatch(v -> v == 0L);
        return new Views.TrialBalance(balanced, net, state.accountCount(), state.lastAppliedSeq());
    }
}
