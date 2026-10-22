package com.offchain.ledger.web;

import com.offchain.ledger.model.CommandResult;
import com.offchain.ledger.model.LedgerCommand;
import com.offchain.ledger.service.LedgerEngine;
import com.offchain.ledger.persistence.EventJournal;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Review the journal and trigger idempotent replays of it into state. */
@Controller("/api/v1/events")
public class EventController {

    private static final int MAX_LIMIT = 10_000;

    private final EventJournal journal;
    private final LedgerEngine engine;

    public EventController(EventJournal journal, LedgerEngine engine) {
        this.journal = journal;
        this.engine = engine;
    }

    @Get
    @ExecuteOn(TaskExecutors.BLOCKING)
    public List<Views.EventView> list(@QueryValue(defaultValue = "1") long fromSeq,
                                      @QueryValue(defaultValue = "100") int limit) {
        return journal.read(fromSeq, Math.clamp(limit, 1, MAX_LIMIT)).stream().map(Views.EventView::of).toList();
    }

    /**
     * Replays the journal through the single writer. Already-applied events are skipped, so this is
     * safe to call at any time; {@code reset=true} wipes Hazelcast state and rebuilds it from seq 1.
     */
    @Post("/replay")
    public CompletableFuture<CommandResult> replay(@QueryValue(defaultValue = "1") long fromSeq,
                                                   @QueryValue(defaultValue = "false") boolean reset) {
        return engine.execute(new LedgerCommand.Replay(fromSeq, reset));
    }
}
