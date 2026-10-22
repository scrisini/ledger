package com.offchain.ledger;

import com.offchain.ledger.model.AccountType;
import com.offchain.ledger.service.LedgerEngine;
import com.offchain.ledger.service.LedgerUnavailableException;
import com.offchain.ledger.web.Requests;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.test.annotation.MockBean;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@MicronautTest(environments = "test")
class LedgerUnavailableTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    LedgerEngine engine;

    @MockBean(LedgerEngine.class)
    LedgerEngine engine() {
        return mock(LedgerEngine.class);
    }

    @Test
    void busyOrTimedOutEngineIsAServiceUnavailableProblem() {
        when(engine.execute(any())).thenReturn(
                CompletableFuture.failedFuture(new LedgerUnavailableException("ledger ring buffer is full; retry later")));

        HttpClientResponseException e = catchThrowableOfType(HttpClientResponseException.class, () -> client.toBlocking()
                .exchange(HttpRequest.POST("/api/v1/accounts", new Requests.OpenAccount("x", AccountType.ASSET, false))));

        assertThat(e.code()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE.getCode());
        assertThat(e.getResponse().getContentType()).contains(MediaType.APPLICATION_JSON_PROBLEM_TYPE);
        assertThat(e.getResponse().getBody(Map.class).orElseThrow())
                .containsEntry("detail", "ledger ring buffer is full; retry later");
    }
}
