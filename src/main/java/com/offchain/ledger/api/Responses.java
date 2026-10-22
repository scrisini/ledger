package com.offchain.ledger.api;

import com.offchain.ledger.command.CommandResult;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;

final class Responses {

    private Responses() {
    }

    static HttpResponse<CommandResult> of(CommandResult result) {
        HttpStatus status = switch (result.status()) {
            case ACCEPTED -> HttpStatus.CREATED;
            case DUPLICATE -> HttpStatus.OK;
            case REJECTED -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        return HttpResponse.status(status).body(result);
    }
}
