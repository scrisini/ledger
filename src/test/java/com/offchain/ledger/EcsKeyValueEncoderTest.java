package com.offchain.ledger;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.offchain.ledger.logging.EcsKeyValueEncoder;
import com.offchain.ledger.logging.LogEvent;
import com.offchain.ledger.logging.LogFields;
import com.offchain.ledger.logging.RequestIds;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guard test for the {@link EcsKeyValueEncoder} workaround: the output must be one valid JSON object
 * with ECS fields, our key-value pairs and the MDC all at the top level. Fails if an encoder upgrade
 * changes the format.
 */
class EcsKeyValueEncoderTest {

    @Test
    void writesKeyValuePairsMdcAndErrorsAsTopLevelEcsFields() throws IOException {
        ILoggingEvent event = capture(() -> {
            try (RequestIds.Scope ignored = RequestIds.bind("req-42")) {
                LogEvent.STATE_APPLY_FAILED.at(org.slf4j.LoggerFactory.getLogger("guard"))
                        .with("seq", 7)
                        .with("replayed", true)
                        .with("reason", "quote \" and newline \n kept safe")
                        .cause(new IllegalStateException("member left"))
                        .log();
            }
        });

        Map<String, Object> json = encode(event);

        assertThat(json)
                .containsEntry("log.level", "ERROR")
                .containsEntry("message", "[LEDGER-3001] " + LogEvent.STATE_APPLY_FAILED.summary())
                .containsEntry("event.code", "LEDGER-3001")
                .containsEntry("event.reference", "docs/runbook.md#ledger-3001")
                .containsEntry("ledger.seq", 7)
                .containsEntry("ledger.replayed", true)
                .containsEntry("ledger.reason", "quote \" and newline \n kept safe")
                .containsEntry(LogFields.REQUEST_ID, "req-42")
                .containsEntry("service.name", "guard-service")
                .containsEntry("error.type", IllegalStateException.class.getName())
                .containsEntry("error.message", "member left")
                .containsKeys("@timestamp", "ecs.version", "error.stack_trace");
    }

    private static Map<String, Object> encode(ILoggingEvent event) throws IOException {
        EcsKeyValueEncoder encoder = new EcsKeyValueEncoder();
        encoder.setContext(new LoggerContext());
        encoder.setServiceName("guard-service");
        encoder.start();
        String line = new String(encoder.encode(event), StandardCharsets.UTF_8);
        assertThat(line).endsWith("\n").doesNotContain("\n{");
        return JsonMapper.createDefault().readValue(line, Argument.mapOf(String.class, Object.class));
    }

    private static ILoggingEvent capture(Runnable logging) {
        Logger logger = (Logger) org.slf4j.LoggerFactory.getLogger("guard");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            logging.run();
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).hasSize(1);
        ILoggingEvent event = appender.list.getFirst();
        event.prepareForDeferredProcessing();
        return event;
    }
}
