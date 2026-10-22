package com.offchain.ledger.web;

import com.offchain.ledger.model.CommandResult;
import com.offchain.ledger.model.Rejection;
import com.offchain.ledger.service.AccountNotFoundException;
import com.offchain.ledger.service.CommandRejectedException;
import com.offchain.ledger.service.LedgerUnavailableException;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Error;
import lombok.extern.slf4j.Slf4j;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Maps domain exceptions to RFC 9457 problem details. Framework errors (bad JSON, bean validation,
 * unknown routes) are rendered in the same format by micronaut-problem-json.
 *
 * <p>The body is built as a plain map rather than a zalando {@code ThrowableProblem}: serialising
 * that as a response body treats it as a Throwable and leaks the server's stack trace.
 */
@Slf4j
@Controller
public class ApiExceptionHandler {

    /** 400 for a malformed entry or a broken double-entry rule; 409 when it conflicts with current state. */
    @Error(global = true, exception = CommandRejectedException.class)
    public HttpResponse<Map<String, Object>> rejected(HttpRequest<?> request, CommandRejectedException e) {
        CommandResult result = e.getResult();
        HttpStatus status = result.rejection() == Rejection.CONFLICT ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST;
        Map<String, Object> problem = problem(request, status, e.getMessage());
        problem.put("reference", result.reference());
        problem.put("seq", result.seq());
        return respond(status, problem);
    }

    @Error(global = true, exception = AccountNotFoundException.class)
    public HttpResponse<Map<String, Object>> notFound(HttpRequest<?> request, AccountNotFoundException e) {
        return respond(HttpStatus.NOT_FOUND, problem(request, HttpStatus.NOT_FOUND, e.getMessage()));
    }

    @Error(global = true, exception = LedgerUnavailableException.class)
    public HttpResponse<Map<String, Object>> unavailable(HttpRequest<?> request, LedgerUnavailableException e) {
        log.warn("{} {}: {}", request.getMethod(), request.getPath(), e.getMessage());
        return respond(HttpStatus.SERVICE_UNAVAILABLE, problem(request, HttpStatus.SERVICE_UNAVAILABLE, e.getMessage()));
    }

    /** RFC 9457 members; extension members are added by the caller. */
    private static Map<String, Object> problem(HttpRequest<?> request, HttpStatus status, String detail) {
        Map<String, Object> problem = new LinkedHashMap<>();
        problem.put("type", "about:blank");
        problem.put("title", status.getReason());
        problem.put("status", status.getCode());
        problem.put("detail", detail);
        problem.put("instance", request.getPath());
        return problem;
    }

    private static HttpResponse<Map<String, Object>> respond(HttpStatus status, Map<String, Object> problem) {
        return HttpResponse.<Map<String, Object>>status(status)
                .contentType(MediaType.APPLICATION_JSON_PROBLEM_TYPE)
                .body(problem);
    }
}
