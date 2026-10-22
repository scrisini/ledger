package com.offchain.ledger;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.offchain.ledger.logging.LogFields;
import com.offchain.ledger.logging.RequestIds;
import com.offchain.ledger.model.AccountType;
import com.offchain.ledger.model.Currency;
import com.offchain.ledger.service.LedgerProcessor;
import com.offchain.ledger.web.Requests;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** Support can follow one request from the caller's error, through the ledger thread, to the log line. */
@MicronautTest(environments = "test")
class RequestTracingTest {

    @Inject
    @Client("/")
    HttpClient client;

    private final ListAppender<ILoggingEvent> processorLog = new ListAppender<>();
    private final Logger processorLogger = (Logger) LoggerFactory.getLogger(LedgerProcessor.class);

    @BeforeEach
    void captureProcessorLog() {
        processorLog.start();
        processorLogger.addAppender(processorLog);
    }

    @AfterEach
    void releaseProcessorLog() {
        processorLogger.detachAppender(processorLog);
    }

    @Test
    void returnsTheCallersRequestIdOrAGeneratedOne() {
        HttpResponse<?> given = client.toBlocking().exchange(HttpRequest.GET("/health").header(RequestIds.HEADER, "caller-123"));
        HttpResponse<?> generated = client.toBlocking().exchange(HttpRequest.GET("/health"));
        HttpResponse<?> unsafe = client.toBlocking().exchange(HttpRequest.GET("/health").header(RequestIds.HEADER, "a b c"));

        assertThat(given.header(RequestIds.HEADER)).isEqualTo("caller-123");
        assertThat(generated.header(RequestIds.HEADER)).matches("[0-9a-f-]{36}");
        assertThat(unsafe.header(RequestIds.HEADER)).matches("[0-9a-f-]{36}");
    }

    @Test
    void aRejectionCarriesTheRequestIdFromTheErrorResponseToTheLedgerThreadsLogLine() {
        var http = client.toBlocking();
        http.exchange(HttpRequest.POST("/api/v1/accounts", new Requests.OpenAccount("trace-cash", AccountType.ASSET, true)));
        http.exchange(HttpRequest.POST("/api/v1/accounts", new Requests.OpenAccount("trace-wallet", AccountType.LIABILITY, false)));

        HttpClientResponseException e = catchThrowableOfType(HttpClientResponseException.class, () -> http.exchange(
                HttpRequest.POST("/api/v1/transfers",
                                new Requests.Transfer("trace-tx", "trace-wallet", "trace-cash", Currency.of("USD"), 1, null))
                        .header(RequestIds.HEADER, "support-ticket-77")));

        assertThat(e.getResponse().header(RequestIds.HEADER)).isEqualTo("support-ticket-77");
        assertThat(e.getResponse().getBody(Map.class).orElseThrow()).containsEntry("requestId", "support-ticket-77");

        ILoggingEvent rejection = processorLog.list.stream()
                .filter(line -> "LEDGER-2001".equals(field(line, LogFields.EVENT_CODE)))
                .filter(line -> "trace-tx".equals(field(line, "ledger.reference")))
                .findFirst().orElseThrow();
        assertThat(rejection.getThreadName()).as("logged on the ledger's own thread").isEqualTo("ledger-processor");
        assertThat(rejection.getMDCPropertyMap()).containsEntry(LogFields.REQUEST_ID, "support-ticket-77");
        assertThat(rejection.getFormattedMessage()).startsWith("[LEDGER-2001] ");
        assertThat(field(rejection, "ledger.rejection")).isEqualTo("CONFLICT");
        assertThat(field(rejection, "ledger.reason")).isEqualTo("insufficient USD balance on trace-wallet");
    }

    private static Object field(ILoggingEvent line, String key) {
        if (line.getKeyValuePairs() == null) {
            return null;
        }
        return line.getKeyValuePairs().stream()
                .filter(pair -> pair.key.equals(key))
                .map(pair -> pair.value)
                .findFirst()
                .map(value -> value instanceof Enum<?> e ? e.name() : value)
                .orElse(null);
    }
}
