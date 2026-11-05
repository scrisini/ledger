package com.offchain.ledger.logging;

import org.slf4j.Logger;
import org.slf4j.event.Level;

/**
 * The catalogue of things the ledger logs for operators and support. Each event has a stable code
 * ({@code LEDGER-nnnn}), a fixed level, and a summary that says what happened, what it means for
 * callers, and what happens next. Its SOP is the section with the same code in
 * {@code docs/runbook.md}.
 *
 * <p>Codes are a contract with support staff, dashboards and alert rules: never reuse or renumber
 * one. Add a new constant (and its runbook section; {@code LogEventCatalogueTest} checks) instead.
 *
 * <ul>
 *   <li>{@code 1xxx}: lifecycle (startup, recovery, shutdown)</li>
 *   <li>{@code 2xxx}: commands (rejections, duplicates, capacity, timeouts)</li>
 *   <li>{@code 3xxx}: journal and state (apply failures, repair, replay)</li>
 * </ul>
 */
public enum LogEvent {

    JOURNAL_OPENED("LEDGER-1001", Level.INFO,
            "Opened the event journal"),
    HAZELCAST_STARTED("LEDGER-1002", Level.INFO,
            "Started the Hazelcast member that holds ledger state"),
    RECOVERY_STARTED("LEDGER-1003", Level.INFO,
            "Replaying the journal into Hazelcast before accepting commands"),
    RECOVERY_COMPLETED("LEDGER-1004", Level.INFO,
            "Ledger state recovered from the journal; ready to accept commands"),
    ENGINE_STARTED("LEDGER-1005", Level.INFO,
            "Ledger engine started and accepting commands"),
    SHUTDOWN_DRAIN_TIMEOUT("LEDGER-1006", Level.WARN,
            "Commands still in flight at shutdown were abandoned; callers can resubmit them with the same txId"),
    ENGINE_STOPPED("LEDGER-1007", Level.INFO,
            "Ledger engine drained and stopped; every queued command was processed"),

    COMMAND_REJECTED("LEDGER-2001", Level.INFO,
            "Command rejected by a ledger rule; journaled as CommandRejected and nothing was posted"),
    DUPLICATE_TRANSACTION("LEDGER-2002", Level.INFO,
            "Transaction already posted; returned the original result and posted nothing again"),
    RING_BUFFER_FULL("LEDGER-2003", Level.WARN,
            "Ledger at capacity; command refused with 503 and not processed, safe to retry"),
    COMMAND_TIMED_OUT("LEDGER-2004", Level.WARN,
            "Command not completed within ledger.command-timeout; it may still be applied, retry with the same txId"),

    STATE_APPLY_FAILED("LEDGER-3001", Level.ERROR,
            "Event journaled but not applied to Hazelcast; state will be repaired from the journal before the next command"),
    STATE_REPAIR_STARTED("LEDGER-3002", Level.WARN,
            "Repairing Hazelcast state from the journal after a failed apply"),
    STATE_RESET("LEDGER-3003", Level.WARN,
            "Hazelcast state wiped by an operator replay; rebuilding it from the journal"),
    COMMAND_PROCESSING_FAILED("LEDGER-3004", Level.ERROR,
            "Unexpected failure while processing a command; the caller got an error and the command may not be journaled"),
    REPLAY_COMPLETED("LEDGER-3005", Level.INFO,
            "Journal replay into Hazelcast completed");

    private final String code;
    private final Level level;
    private final String summary;

    LogEvent(String code, Level level, String summary) {
        this.code = code;
        this.level = level;
        this.summary = summary;
    }

    public String code() {
        return code;
    }

    public Level level() {
        return level;
    }

    public String summary() {
        return summary;
    }

    /** Link to this event's SOP: the anchor with its code in the runbook. */
    public String reference() {
        return "docs/runbook.md#" + code.toLowerCase();
    }

    /** Starts a log line for this event: {@code LogEvent.X.at(log).with("seq", 42).cause(e).log()}. */
    public EventLog at(Logger logger) {
        return new EventLog(logger, this);
    }
}
