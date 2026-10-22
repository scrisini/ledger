package com.offchain.ledger;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.offchain.ledger.logging.LogFields;
import com.offchain.ledger.logging.RequestIds;
import com.offchain.ledger.model.Currency;
import com.offchain.ledger.persistence.LedgerState;
import com.offchain.ledger.service.LedgerProcessor;
import com.offchain.ledger.web.Requests;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import com.hazelcast.core.HazelcastInstance;
import com.offchain.ledger.metrics.LedgerMetrics;
import com.offchain.ledger.model.Account;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** The runbook's LEDGER-3004 SOP: an unexpected failure is logged with its code and request id, and the caller gets 500. */
@MicronautTest(environments = "test")
@Property(name = ProcessingFailureTest.FAILING_STATE, value = "true")
class ProcessingFailureTest {

    static final String FAILING_STATE = "test.failing-ledger-state";

    /** Hazelcast that fails when an account is read, as if a member left mid-command. */
    @Singleton
    @Replaces(LedgerState.class)
    @Requires(property = FAILING_STATE, value = "true")
    static class FailingLedgerState extends LedgerState {
        FailingLedgerState(HazelcastInstance hazelcast, LedgerMetrics metrics) {
            super(hazelcast, metrics);
        }

        @Override
        public Optional<Account> account(String accountId) {
            throw new IllegalStateException("hazelcast member left");
        }
    }

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void anUnexpectedFailureIsLoggedAsLedger3004WithTheRequestIdAndTheCallerGets500() {
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        Logger processorLogger = (Logger) LoggerFactory.getLogger(LedgerProcessor.class);
        processorLogger.addAppender(captured);
        try {
            HttpClientResponseException e = catchThrowableOfType(HttpClientResponseException.class, () ->
                    client.toBlocking().exchange(HttpRequest.POST("/api/v1/transfers",
                                    new Requests.Transfer("boom-tx", "a", "b", Currency.of("USD"), 1, null))
                            .header(RequestIds.HEADER, "incident-9")));

            assertThat(e.code()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR.getCode());
            assertThat(e.getResponse().header(RequestIds.HEADER)).isEqualTo("incident-9");
        } finally {
            processorLogger.detachAppender(captured);
        }

        ILoggingEvent failure = captured.list.stream()
                .filter(line -> line.getKeyValuePairs() != null && line.getKeyValuePairs().stream()
                        .anyMatch(pair -> pair.key.equals(LogFields.EVENT_CODE) && "LEDGER-3004".equals(pair.value)))
                .findFirst().orElseThrow();
        assertThat(failure.getLevel().toString()).isEqualTo("ERROR");
        assertThat(failure.getMDCPropertyMap()).containsEntry(LogFields.REQUEST_ID, "incident-9");
        assertThat(failure.getThrowableProxy().getMessage()).isEqualTo("hazelcast member left");
        assertThat(failure.getKeyValuePairs()).anyMatch(pair -> pair.key.equals("ledger.reference") && "boom-tx".equals(pair.value));
    }
}
