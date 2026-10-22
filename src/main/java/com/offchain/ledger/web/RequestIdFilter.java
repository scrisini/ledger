package com.offchain.ledger.web;

import com.offchain.ledger.logging.LogFields;
import com.offchain.ledger.logging.RequestIds;
import io.micronaut.context.propagation.slf4j.MdcPropagationContext;
import io.micronaut.core.propagation.MutablePropagatedContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ResponseFilter;
import io.micronaut.http.annotation.ServerFilter;

import java.util.Map;

/**
 * Gives every request an id ({@link RequestIds}), puts it in the logging context so each log line
 * written while handling the request carries {@code http.request.id}, and returns it in the
 * {@code X-Request-Id} response header. Micronaut restores the logging context on whichever thread
 * runs the request; the ledger engine carries it onto its own threads.
 */
@ServerFilter(ServerFilter.MATCH_ALL_PATTERN)
public class RequestIdFilter {

    static final String ATTRIBUTE = "ledger.request-id";

    @RequestFilter
    public void assignRequestId(HttpRequest<?> request, MutablePropagatedContext context) {
        String requestId = RequestIds.acceptOrGenerate(request.getHeaders().get(RequestIds.HEADER));
        request.setAttribute(ATTRIBUTE, requestId);
        context.add(new MdcPropagationContext(Map.of(LogFields.REQUEST_ID, requestId)));
    }

    @ResponseFilter
    public void returnRequestId(HttpRequest<?> request, MutableHttpResponse<?> response) {
        request.getAttribute(ATTRIBUTE, String.class).ifPresent(id -> response.header(RequestIds.HEADER, id));
    }
}
