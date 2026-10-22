package com.offchain.ledger.web;

import com.offchain.ledger.model.CommandResult;
import com.offchain.ledger.model.InvalidCurrencyException;
import com.offchain.ledger.model.Rejection;
import com.offchain.ledger.service.AccountNotFoundException;
import com.offchain.ledger.service.CommandRejectedException;
import com.offchain.ledger.service.LedgerUnavailableException;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Error;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Maps domain exceptions to RFC 9457 problem details. Framework errors (bad JSON, bean validation,
 * unknown routes) are rendered in the same format by micronaut-problem-json.
 *
 * <p>The body is built as a plain map rather than a zalando {@code ThrowableProblem}: serialising
 * that as a response body treats it as a Throwable and leaks the server's stack trace.
 */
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

    /**
     * 400 when the request body can't be turned into the expected types. If the cause is an invalid
     * domain value (a bad currency code), its message says exactly what's wrong. Otherwise the
     * detail stays generic, because deserializer messages expose internal class names.
     */
    @Error(global = true, exception = ConversionErrorException.class)
    public HttpResponse<Map<String, Object>> unreadable(HttpRequest<?> request, ConversionErrorException e) {
        String detail = "the request could not be read: check the field names and value types";
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof InvalidCurrencyException invalid) {
                detail = invalid.getMessage();
                break;
            }
        }
        return respond(HttpStatus.BAD_REQUEST, problem(request, HttpStatus.BAD_REQUEST, detail));
    }

    @Error(global = true, exception = LedgerUnavailableException.class)
    public HttpResponse<Map<String, Object>> unavailable(HttpRequest<?> request, LedgerUnavailableException e) {
        // already logged where it happened, as LEDGER-2003 or LEDGER-2004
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
        // quoted by callers to support; finds every log line for this request
        request.getAttribute(RequestIdFilter.ATTRIBUTE, String.class).ifPresent(id -> problem.put("requestId", id));
        return problem;
    }

    private static HttpResponse<Map<String, Object>> respond(HttpStatus status, Map<String, Object> problem) {
        return HttpResponse.<Map<String, Object>>status(status)
                .contentType(MediaType.APPLICATION_JSON_PROBLEM_TYPE)
                .body(problem);
    }
}
