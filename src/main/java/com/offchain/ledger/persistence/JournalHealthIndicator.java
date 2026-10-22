package com.offchain.ledger.persistence;

import io.micronaut.health.HealthStatus;
import io.micronaut.management.health.indicator.AbstractHealthIndicator;
import jakarta.inject.Singleton;
import net.openhft.chronicle.queue.ChronicleQueue;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/** UP while the journal is open and its directory is writable; reports how far state lags it. */
@Singleton
public class JournalHealthIndicator extends AbstractHealthIndicator<Map<String, Object>> {

    private final ChronicleQueue queue;
    private final EventJournal journal;
    private final LedgerState state;

    public JournalHealthIndicator(ChronicleQueue queue, EventJournal journal, LedgerState state) {
        this.queue = queue;
        this.journal = journal;
        this.state = state;
    }

    @Override
    protected Map<String, Object> getHealthInformation() {
        Map<String, Object> details = new LinkedHashMap<>();
        File dir = queue.file();
        details.put("path", dir.getPath());
        if (queue.isClosed() || !dir.canWrite()) {
            healthStatus = HealthStatus.DOWN;
            details.put("error", queue.isClosed() ? "journal is closed" : "journal directory is not writable");
            return details;
        }
        long journalSeq = journal.lastSeq();
        long appliedSeq = state.lastAppliedSeq();
        details.put("lastSeq", journalSeq);
        details.put("lastAppliedSeq", appliedSeq);
        healthStatus = HealthStatus.UP;
        return details;
    }

    @Override
    protected String getName() {
        return "journal";
    }
}
