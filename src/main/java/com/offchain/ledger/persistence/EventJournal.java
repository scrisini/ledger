package com.offchain.ledger.persistence;

import com.offchain.ledger.model.LedgerEvent;
import com.offchain.ledger.metrics.LedgerMetrics;
import net.openhft.chronicle.queue.ChronicleQueue;
import net.openhft.chronicle.queue.ExcerptAppender;
import net.openhft.chronicle.queue.ExcerptTailer;
import net.openhft.chronicle.queue.TailerDirection;
import net.openhft.chronicle.wire.DocumentContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Append-only event log backed by a memory-mapped Chronicle Queue.
 *
 * <p>Writes must come from a single thread (the ledger processor); Chronicle appenders are
 * thread-confined. Reads create their own tailer and are safe from any thread, concurrently
 * with the writer.
 */
@Component
public class EventJournal {

    private final ChronicleQueue queue;
    private final LedgerMetrics metrics;
    private ExcerptAppender appender;

    @Autowired
    public EventJournal(ChronicleQueue queue, LedgerMetrics metrics) {
        this.queue = queue;
        this.metrics = metrics;
    }

    /** Appends the event. Single-writer only. */
    public void append(LedgerEvent event) {
        metrics.journalAppend().time(() -> write(event));
    }

    /** Streams events with {@code seq >= fromSeq} in journal order. Returns how many were streamed. */
    public long forEach(long fromSeq, Consumer<LedgerEvent> consumer) {
        return scan(fromSeq, Long.MAX_VALUE, consumer);
    }

    /** Up to {@code limit} events with {@code seq >= fromSeq}, in journal order. */
    public List<LedgerEvent> read(long fromSeq, int limit) {
        List<LedgerEvent> events = new ArrayList<>(Math.min(limit, 1024));
        scan(fromSeq, limit, events::add);
        return events;
    }

    /** Sequence of the last journaled event, or 0 if the journal is empty. */
    public long lastSeq() {
        return metrics.journalRead().time(this::readLastSeq);
    }

    private long scan(long fromSeq, long limit, Consumer<LedgerEvent> consumer) {
        long count = metrics.journalRead().time(() -> readEvents(fromSeq, limit, consumer));
        metrics.eventsRead(count);
        return count;
    }

    private void write(LedgerEvent event) {
        try (DocumentContext dc = appender().writingDocument()) {
            EventCodec.write(event, dc.wire().bytes());
        }
    }

    private ExcerptAppender appender() {
        if (appender == null) {
            appender = queue.createAppender();
        }
        return appender;
    }

    private long readEvents(long fromSeq, long limit, Consumer<LedgerEvent> consumer) {
        long count = 0;
        try (ExcerptTailer tailer = queue.createTailer()) {
            while (count < limit) {
                try (DocumentContext dc = tailer.readingDocument()) {
                    if (!dc.isPresent()) {
                        break;
                    }
                    LedgerEvent event = EventCodec.read(dc.wire().bytes());
                    if (event.seq() >= fromSeq) {
                        consumer.accept(event);
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private long readLastSeq() {
        try (ExcerptTailer tailer = queue.createTailer().direction(TailerDirection.BACKWARD).toEnd();
             DocumentContext dc = tailer.readingDocument()) {
            return dc.isPresent() ? EventCodec.read(dc.wire().bytes()).seq() : 0L;
        }
    }
}
