package com.offchain.ledger;

import com.offchain.ledger.model.AccountType;
import com.offchain.ledger.model.CommandResult;
import com.offchain.ledger.model.LedgerCommand;
import com.offchain.ledger.persistence.EventJournal;
import com.offchain.ledger.service.LedgerEngine;
import io.micronaut.test.annotation.MockBean;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

@MicronautTest(environments = "test")
class ClockTest {

    private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");

    @Inject
    LedgerEngine engine;
    @Inject
    EventJournal journal;

    @MockBean(Clock.class)
    Clock clock() {
        return Clock.fixed(NOW, ZoneOffset.UTC);
    }

    @Test
    void eventsAreStampedFromTheInjectedClock() {
        CommandResult result = engine.execute(new LedgerCommand.OpenAccount("clocked", AccountType.ASSET, false)).join();

        assertThat(journal.read(result.seq(), 1).getFirst().timestampMillis()).isEqualTo(NOW.toEpochMilli());
    }
}
