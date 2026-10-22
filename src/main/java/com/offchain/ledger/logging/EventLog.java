package com.offchain.ledger.logging;

import org.slf4j.Logger;
import org.slf4j.spi.LoggingEventBuilder;

/**
 * One log line for a {@link LogEvent}. Writes the event's level and its message as
 * {@code [LEDGER-nnnn] summary}, plus structured fields: {@code event.code}, {@code event.reference}
 * (the SOP link) and any {@code ledger.*} details added with {@link #with}. In JSON logs every field
 * is a top-level, searchable key; in text logs they're appended as {@code key="value"}.
 *
 * <p>Log identifiers (txId, seq, account id) and reasons, never whole commands, request bodies or
 * secrets.
 */
public final class EventLog {

    private final LoggingEventBuilder builder;

    EventLog(Logger logger, LogEvent event) {
        this.builder = logger.atLevel(event.level())
                .setMessage("[" + event.code() + "] " + event.summary())
                .addKeyValue(LogFields.EVENT_CODE, event.code())
                .addKeyValue(LogFields.EVENT_REFERENCE, event.reference());
    }

    /** Adds a detail as the field {@code ledger.<name>}, e.g. {@code with("tx_id", "dep-1")}. */
    public EventLog with(String name, Object value) {
        builder.addKeyValue(LogFields.LEDGER_PREFIX + name, value);
        return this;
    }

    /** Attaches the exception; JSON logs record it as {@code error.type}, {@code error.message} and {@code error.stack_trace}. */
    public EventLog cause(Throwable cause) {
        builder.setCause(cause);
        return this;
    }

    public void log() {
        builder.log();
    }
}
