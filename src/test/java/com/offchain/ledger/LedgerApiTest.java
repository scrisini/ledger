package com.offchain.ledger;

import com.offchain.ledger.api.Requests;
import com.offchain.ledger.domain.AccountType;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@MicronautTest(environments = "test")
class LedgerApiTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void endToEndOverHttp() {
        var http = client.toBlocking();
        http.exchange(HttpRequest.POST("/accounts", new Requests.OpenAccount("api-cash", AccountType.ASSET, true)));
        http.exchange(HttpRequest.POST("/accounts", new Requests.OpenAccount("api-wallet", AccountType.LIABILITY, false)));

        HttpResponse<Map> created = http.exchange(HttpRequest.POST("/ledger/transfers",
                new Requests.Transfer("api-tx-1", "api-cash", "api-wallet", "USDC", 2_500, "deposit")), Map.class);
        assertThat(created.code()).isEqualTo(HttpStatus.CREATED.getCode());

        HttpResponse<Map> duplicate = http.exchange(HttpRequest.POST("/ledger/transfers",
                new Requests.Transfer("api-tx-1", "api-cash", "api-wallet", "USDC", 2_500, "deposit")), Map.class);
        assertThat(duplicate.code()).isEqualTo(HttpStatus.OK.getCode());

        Map<?, ?> wallet = http.retrieve(HttpRequest.GET("/accounts/api-wallet"), Map.class);
        assertThat((Map<Object, Object>) wallet.get("balances")).containsEntry("USDC", 2_500);

        assertThatThrownBy(() -> http.exchange(HttpRequest.POST("/ledger/transfers",
                new Requests.Transfer("api-tx-2", "api-wallet", "api-cash", "USDC", 9_999, null))))
                .isInstanceOfSatisfying(HttpClientResponseException.class,
                        e -> assertThat(e.code()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY.getCode()));

        Map<?, ?> trial = http.retrieve(HttpRequest.GET("/ledger/trial-balance"), Map.class);
        assertThat(trial.get("balanced")).isEqualTo(true);

        List<Map> events = http.retrieve(HttpRequest.GET("/events?fromSeq=1&limit=50"), Argument.listOf(Map.class));
        assertThat(events).extracting(e -> e.get("type")).contains("AccountOpened", "JournalPosted", "CommandRejected");

        String prometheus = http.retrieve(HttpRequest.GET("/prometheus"), String.class);
        assertThat(prometheus).contains("ledger_command_latency_seconds", "ledger_journal_append_seconds", "ledger_events_total");
    }
}
