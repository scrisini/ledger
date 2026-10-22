package com.offchain.ledger.persistence;

import com.offchain.ledger.model.AccountType;
import com.offchain.ledger.model.Currency;
import com.offchain.ledger.model.Direction;
import com.offchain.ledger.model.LedgerEvent;
import com.offchain.ledger.model.Posting;
import net.openhft.chronicle.bytes.Bytes;

import java.util.ArrayList;
import java.util.List;

/**
 * Compact binary encoding of {@link LedgerEvent}s into Chronicle excerpts. Hand-written rather than
 * reflective so encoding is allocation-light and the on-disk format is explicit and versioned.
 */
public final class EventCodec {

    static final byte VERSION = 1;
    static final byte ACCOUNT_OPENED = 1;
    static final byte JOURNAL_POSTED = 2;
    static final byte COMMAND_REJECTED = 3;

    private EventCodec() {
    }

    public static void write(LedgerEvent event, Bytes<?> out) {
        out.writeByte(VERSION);
        switch (event) {
            case LedgerEvent.AccountOpened e -> {
                out.writeByte(ACCOUNT_OPENED);
                header(e, out);
                out.writeUtf8(e.accountId());
                out.writeByte((byte) e.accountType().ordinal());
                out.writeBoolean(e.allowNegative());
            }
            case LedgerEvent.JournalPosted e -> {
                out.writeByte(JOURNAL_POSTED);
                header(e, out);
                out.writeUtf8(e.txId());
                out.writeUtf8(e.description());
                out.writeStopBit(e.postings().size());
                for (Posting p : e.postings()) {
                    out.writeUtf8(p.accountId());
                    out.writeUtf8(p.currency().code());
                    out.writeByte((byte) p.direction().ordinal());
                    out.writeLong(p.amount());
                }
            }
            case LedgerEvent.CommandRejected e -> {
                out.writeByte(COMMAND_REJECTED);
                header(e, out);
                out.writeUtf8(e.reference());
                out.writeUtf8(e.reason());
            }
        }
    }

    public static LedgerEvent read(Bytes<?> in) {
        byte version = in.readByte();
        if (version != VERSION) {
            throw new IllegalStateException("Unsupported event version " + version);
        }
        byte kind = in.readByte();
        long seq = in.readLong();
        long ts = in.readLong();
        return switch (kind) {
            case ACCOUNT_OPENED -> new LedgerEvent.AccountOpened(seq, ts, in.readUtf8(),
                    AccountType.values()[in.readByte()], in.readBoolean());
            case JOURNAL_POSTED -> {
                String txId = in.readUtf8();
                String description = in.readUtf8();
                int n = (int) in.readStopBit();
                List<Posting> postings = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    postings.add(new Posting(in.readUtf8(), Currency.of(in.readUtf8()),
                            Direction.values()[in.readByte()], in.readLong()));
                }
                yield new LedgerEvent.JournalPosted(seq, ts, txId, description, postings);
            }
            case COMMAND_REJECTED -> new LedgerEvent.CommandRejected(seq, ts, in.readUtf8(), in.readUtf8());
            default -> throw new IllegalStateException("Unknown event kind " + kind);
        };
    }

    private static void header(LedgerEvent e, Bytes<?> out) {
        out.writeLong(e.seq());
        out.writeLong(e.timestampMillis());
    }
}
