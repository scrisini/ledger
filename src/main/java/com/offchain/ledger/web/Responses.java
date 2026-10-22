package com.offchain.ledger.web;

import com.offchain.ledger.model.CommandResult;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;

final class Responses {

    private Responses() {
    }

    static HttpResponse<CommandResult> of(CommandResult result) {
        // Rejections never get here: LedgerEngine.execute turns them into CommandRejectedException.
        HttpStatus status = result.status() == CommandResult.Status.ACCEPTED ? HttpStatus.CREATED : HttpStatus.OK;
        return HttpResponse.status(status).body(result);
    }
}
