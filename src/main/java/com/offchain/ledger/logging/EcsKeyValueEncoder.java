package com.offchain.ledger.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import co.elastic.logging.EcsJsonSerializer;
import co.elastic.logging.JsonUtils;
import co.elastic.logging.logback.EcsEncoder;
import org.slf4j.event.KeyValuePair;

import java.util.List;

/**
 * ECS JSON encoder that also writes SLF4J 2 key-value pairs as top-level fields.
 *
 * <p>Workaround: logback-ecs-encoder 1.8.0 writes the MDC but ignores
 * {@code ILoggingEvent.getKeyValuePairs()}, so {@code event.code} and the {@code ledger.*} details
 * from {@link EventLog} would be dropped. This uses the encoder's documented {@code addCustomFields}
 * hook and its own escaping. Whole numbers and booleans are written as JSON numbers and booleans, so
 * log processors can range-query them ({@code ledger.seq > 100}); everything else is a string.
 * {@code EcsKeyValueEncoderTest} parses the output as JSON, so it fails if an upgrade changes the
 * format; if a later version supports key-value pairs, delete this class.
 */
public class EcsKeyValueEncoder extends EcsEncoder {

    @Override
    protected void addCustomFields(ILoggingEvent event, StringBuilder builder) {
        List<KeyValuePair> pairs = event.getKeyValuePairs();
        if (pairs == null) {
            return;
        }
        for (KeyValuePair pair : pairs) {
            if (isJsonLiteral(pair.value)) {
                builder.append('"');
                JsonUtils.quoteAsString(pair.key, builder);
                builder.append("\":").append(pair.value).append(',');
            } else {
                EcsJsonSerializer.serializeMdcEntry(builder, pair.key, String.valueOf(pair.value));
            }
        }
    }

    /** Values that are already valid JSON literals: whole numbers and booleans (not floats: NaN isn't JSON). */
    private static boolean isJsonLiteral(Object value) {
        return value instanceof Long || value instanceof Integer || value instanceof Short
                || value instanceof Byte || value instanceof Boolean;
    }
}
