package com.offchain.ledger.journal;

import com.offchain.ledger.event.EventCodec;
import com.offchain.ledger.event.LedgerEvent;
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
    private ExcerptAppender appender;

    @Autowired
    public EventJournal(ChronicleQueue queue) {
        this.queue = queue;
    }

    /** Appends the event and returns its Chronicle index. Single-writer only. */
    public long append(LedgerEvent event) {
        if (appender == null) {
            appender = queue.createAppender();
        }
        try (DocumentContext dc = appender.writingDocument()) {
            EventCodec.write(event, dc.wire().bytes());
        }
        return appender.lastIndexAppended();
    }

    /** Streams events with {@code seq >= fromSeq} in journal order. Returns the number visited. */
    public long forEach(long fromSeq, Consumer<LedgerEvent> consumer) {
        long visited = 0;
        try (ExcerptTailer tailer = queue.createTailer()) {
            while (true) {
                try (DocumentContext dc = tailer.readingDocument()) {
                    if (!dc.isPresent()) {
                        return visited;
                    }
                    LedgerEvent event = EventCodec.read(dc.wire().bytes());
                    if (event.seq() >= fromSeq) {
                        consumer.accept(event);
                        visited++;
                    }
                }
            }
        }
    }

    public List<LedgerEvent> read(long fromSeq, int limit) {
        List<LedgerEvent> events = new ArrayList<>(Math.min(limit, 1024));
        try (ExcerptTailer tailer = queue.createTailer()) {
            while (events.size() < limit) {
                try (DocumentContext dc = tailer.readingDocument()) {
                    if (!dc.isPresent()) {
                        break;
                    }
                    LedgerEvent event = EventCodec.read(dc.wire().bytes());
                    if (event.seq() >= fromSeq) {
                        events.add(event);
                    }
                }
            }
        }
        return events;
    }

    /** Sequence of the last journaled event, or 0 if the journal is empty. */
    public long lastSeq() {
        try (ExcerptTailer tailer = queue.createTailer().direction(TailerDirection.BACKWARD).toEnd()) {
            try (DocumentContext dc = tailer.readingDocument()) {
                return dc.isPresent() ? EventCodec.read(dc.wire().bytes()).seq() : 0L;
            }
        }
    }
}
