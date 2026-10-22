package com.offchain.ledger;

import com.offchain.ledger.model.AccountType;
import com.offchain.ledger.model.Currency;
import com.offchain.ledger.web.Requests;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

@MicronautTest(environments = "test")
class LedgerApiTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    @SuppressWarnings("unchecked")
    void endToEndOverHttp() {
        BlockingHttpClient http = client.toBlocking();
        open(http, "api-cash", AccountType.ASSET, true);
        open(http, "api-wallet", AccountType.LIABILITY, false);

        HttpResponse<Map> created = http.exchange(HttpRequest.POST("/api/v1/transfers",
                new Requests.Transfer("api-tx-1", "api-cash", "api-wallet", Currency.of("USDC"), 2_500, "deposit")), Map.class);
        assertThat(created.code()).isEqualTo(HttpStatus.CREATED.getCode());

        HttpResponse<Map> duplicate = http.exchange(HttpRequest.POST("/api/v1/transfers",
                new Requests.Transfer("api-tx-1", "api-cash", "api-wallet", Currency.of("USDC"), 2_500, "deposit")), Map.class);
        assertThat(duplicate.code()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(duplicate.body()).containsEntry("status", "DUPLICATE");

        Map<String, Object> wallet = http.retrieve(HttpRequest.GET("/api/v1/accounts/api-wallet"), Map.class);
        assertThat((Map<Object, Object>) wallet.get("balances")).containsEntry("USDC", 2_500);

        Map<?, ?> trial = http.retrieve(HttpRequest.GET("/api/v1/trial-balance"), Map.class);
        assertThat(trial.get("balanced")).isEqualTo(true);

        List<Map> events = http.retrieve(HttpRequest.GET("/api/v1/events?fromSeq=1&limit=50"), Argument.listOf(Map.class));
        assertThat(events).extracting(e -> e.get("type")).contains("AccountOpened", "JournalPosted");

        // a currency is still a plain code in JSON: its type isn't part of the wire format
        Map<?, ?> deposit = events.stream().filter(e -> "api-tx-1".equals(e.get("reference"))).findFirst().orElseThrow();
        List<Object> currencies = ((List<Map<?, ?>>) deposit.get("postings")).stream()
                .map(posting -> (Object) posting.get("currency"))
                .toList();
        assertThat(currencies).containsOnly("USDC");
    }

    @Test
    void insufficientFundsIsAConflictProblem() {
        BlockingHttpClient http = client.toBlocking();
        open(http, "conflict-cash", AccountType.ASSET, true);
        open(http, "conflict-wallet", AccountType.LIABILITY, false);

        HttpClientResponseException e = post(http, "/api/v1/transfers",
                new Requests.Transfer("conflict-tx", "conflict-wallet", "conflict-cash", Currency.of("USD"), 1, null));

        assertProblem(e, HttpStatus.CONFLICT, "insufficient USD balance on conflict-wallet");
        assertThat(problem(e)).containsEntry("reference", "conflict-tx").containsKey("seq");
    }

    @Test
    void unbalancedEntryIsABadRequestProblem() {
        BlockingHttpClient http = client.toBlocking();
        open(http, "bad-a", AccountType.ASSET, true);
        open(http, "bad-b", AccountType.ASSET, true);

        HttpClientResponseException e = post(http, "/api/v1/journal-entries", Map.of("txId", "bad-tx", "postings", List.of(
                Map.of("accountId", "bad-a", "currency", "EUR", "direction", "DEBIT", "amount", 10),
                Map.of("accountId", "bad-b", "currency", "EUR", "direction", "CREDIT", "amount", 9))));

        assertProblem(e, HttpStatus.BAD_REQUEST, "debits and credits do not balance for EUR (net 1)");
    }

    @Test
    void duplicateAccountIsAConflictProblem() {
        BlockingHttpClient http = client.toBlocking();
        open(http, "twice", AccountType.ASSET, false);

        HttpClientResponseException e = post(http, "/api/v1/accounts", new Requests.OpenAccount("twice", AccountType.ASSET, false));

        assertProblem(e, HttpStatus.CONFLICT, "account twice already exists");
    }

    @Test
    void unknownAccountIsANotFoundProblem() {
        HttpClientResponseException e = catchThrowableOfType(HttpClientResponseException.class,
                () -> client.toBlocking().exchange(HttpRequest.GET("/api/v1/accounts/nobody")));

        assertProblem(e, HttpStatus.NOT_FOUND, "account nobody does not exist");
    }

    @Test
    void invalidBodyIsABadRequestProblem() {
        HttpClientResponseException e = post(client.toBlocking(), "/api/v1/transfers",
                Map.of("txId", "", "debitAccount", "a", "creditAccount", "b", "currency", "USD", "amount", -5));

        assertThat(e.code()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        assertThat(e.getResponse().getContentType()).contains(MediaType.APPLICATION_JSON_PROBLEM_TYPE);
        assertThat(problem(e)).containsEntry("status", 400).doesNotContainKeys("stackTrace", "cause");
    }

    @Test
    void invalidCurrencyCodeIsABadRequestProblem() {
        HttpClientResponseException e = post(client.toBlocking(), "/api/v1/transfers",
                Map.of("txId", "bad-ccy", "debitAccount", "a", "creditAccount", "b", "currency", "usd", "amount", 5));

        assertThat(e.code()).isEqualTo(HttpStatus.BAD_REQUEST.getCode());
        assertThat(e.getResponse().getContentType()).contains(MediaType.APPLICATION_JSON_PROBLEM_TYPE);
        assertProblem(e, HttpStatus.BAD_REQUEST,
                "invalid currency code 'usd': expected 2 to 12 upper-case letters or digits, such as USD or USDC");
    }

    @Test
    void unreadableBodyIsABadRequestProblemWithoutInternals() {
        HttpClientResponseException e = post(client.toBlocking(), "/api/v1/transfers",
                Map.of("txId", "bad-amount", "debitAccount", "a", "creditAccount", "b", "currency", "USD", "amount", "lots"));

        assertProblem(e, HttpStatus.BAD_REQUEST, "the request could not be read: check the field names and value types");
    }

    @Test
    void exposesLedgerAndHttpMetrics() {
        BlockingHttpClient http = client.toBlocking();
        open(http, "metrics-acct", AccountType.ASSET, true);

        String prometheus = http.retrieve(HttpRequest.GET("/prometheus"), String.class);

        assertThat(prometheus).contains(
                "ledger_command_latency_seconds",
                "ledger_journal_append_seconds_count{outcome=\"success\"}",
                "ledger_state_apply_seconds_count{outcome=\"success\"}",
                "ledger_state_read_seconds_count{outcome=\"success\"}",
                "ledger_events_total",
                "http_server_requests_seconds{",
                "quantile=\"0.95\"");
    }

    private static void open(BlockingHttpClient http, String id, AccountType type, boolean allowNegative) {
        http.exchange(HttpRequest.POST("/api/v1/accounts", new Requests.OpenAccount(id, type, allowNegative)));
    }

    private static HttpClientResponseException post(BlockingHttpClient http, String path, Object body) {
        return catchThrowableOfType(HttpClientResponseException.class, () -> http.exchange(HttpRequest.POST(path, body)));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> problem(HttpClientResponseException e) {
        return e.getResponse().getBody(Map.class).orElseThrow();
    }

    private static void assertProblem(HttpClientResponseException e, HttpStatus status, String detail) {
        assertThat(e).as("expected an HTTP error").isNotNull();
        assertThat(e.code()).isEqualTo(status.getCode());
        assertThat(e.getResponse().getContentType()).contains(MediaType.APPLICATION_JSON_PROBLEM_TYPE);
        assertThat(problem(e))
                .containsEntry("status", status.getCode())
                .containsEntry("title", status.getReason())
                .containsEntry("detail", detail)
                .doesNotContainKeys("stackTrace", "cause", "parameters");
    }
}
