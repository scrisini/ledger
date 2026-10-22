package com.offchain.ledger;

import com.offchain.ledger.model.AccountType;
import com.offchain.ledger.model.Currency;
import com.offchain.ledger.model.Direction;
import com.offchain.ledger.model.Posting;
import com.offchain.ledger.persistence.EventCodec;
import com.offchain.ledger.model.LedgerEvent;
import net.openhft.chronicle.bytes.Bytes;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EventCodecTest {

    private static final Currency USD = Currency.of("USD");
    private static final Currency EUR = Currency.of("EUR");

    @Test
    void roundTripsEveryEventType() {
        List<LedgerEvent> events = List.of(
                new LedgerEvent.AccountOpened(1, 100, "cash", AccountType.ASSET, true),
                new LedgerEvent.JournalPosted(2, 200, "tx-1", "fx trade", List.of(
                        new Posting("a", USD, Direction.DEBIT, 10_000),
                        new Posting("b", USD, Direction.CREDIT, 10_000),
                        new Posting("b", EUR, Direction.DEBIT, 9_200),
                        new Posting("a", EUR, Direction.CREDIT, 9_200))),
                new LedgerEvent.CommandRejected(3, 300, "tx-2", "insufficient USD balance on a"));

        Bytes<?> bytes = Bytes.allocateElasticOnHeap();
        for (LedgerEvent event : events) {
            bytes.clear();
            EventCodec.write(event, bytes);
            assertThat(EventCodec.read(bytes)).isEqualTo(event);
        }
    }
}
