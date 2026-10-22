package com.offchain.ledger;

import com.offchain.ledger.model.CommandResult;
import com.offchain.ledger.model.CommandResult.Status;
import com.offchain.ledger.model.LedgerCommand;
import com.offchain.ledger.model.Account;
import com.offchain.ledger.model.AccountType;
import com.offchain.ledger.model.Currency;
import com.offchain.ledger.model.Direction;
import com.offchain.ledger.model.Posting;
import com.offchain.ledger.service.LedgerEngine;
import com.offchain.ledger.model.LedgerEvent;
import com.offchain.ledger.persistence.EventJournal;
import com.offchain.ledger.persistence.LedgerState;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

@MicronautTest(environments = "test")
class LedgerEngineTest {

    private static final Currency USD = Currency.of("USD");
    private static final Currency EUR = Currency.of("EUR");
    private static final Currency BTC = Currency.of("BTC");
    private static final Currency GBP = Currency.of("GBP");

    @Inject
    LedgerEngine engine;
    @Inject
    LedgerState state;
    @Inject
    EventJournal journal;

    @Test
    void transferMovesFundsAndKeepsBooksBalanced() {
        String cash = open(AccountType.ASSET, true);
        String alice = open(AccountType.LIABILITY, false);
        String bob = open(AccountType.LIABILITY, false);

        assertThat(post(id(), debit(cash, USD, 50_00), credit(alice, USD, 50_00)).status()).isEqualTo(Status.ACCEPTED);
        assertThat(post(id(), debit(alice, USD, 20_00), credit(bob, USD, 20_00)).status()).isEqualTo(Status.ACCEPTED);

        assertThat(balance(alice, USD)).isEqualTo(30_00);
        assertThat(balance(bob, USD)).isEqualTo(20_00);
        assertThat(balance(cash, USD)).isEqualTo(50_00);
        assertThat(state.trialBalance().values()).allMatch(v -> v == 0L);
    }

    @Test
    void accountsHoldBalancesInManyCurrencies() {
        String treasury = open(AccountType.ASSET, true);
        String wallet = open(AccountType.LIABILITY, false);

        post(id(), debit(treasury, USD, 1_000_00), credit(wallet, USD, 1_000_00),
                debit(treasury, BTC, 5_000_000), credit(wallet, BTC, 5_000_000));
        // FX: wallet sells 100 USD for 92 EUR
        CommandResult fx = post(id(),
                debit(wallet, USD, 100_00), credit(treasury, USD, 100_00),
                debit(treasury, EUR, 92_00), credit(wallet, EUR, 92_00));

        assertThat(fx.status()).isEqualTo(Status.ACCEPTED);
        assertThat(state.account(wallet).orElseThrow().naturalBalances())
                .containsExactlyInAnyOrderEntriesOf(Map.of(USD, 900_00L, EUR, 92_00L, BTC, 5_000_000L));
    }

    @Test
    void duplicateTxIdIsIdempotent() {
        String cash = open(AccountType.ASSET, true);
        String wallet = open(AccountType.LIABILITY, false);
        String txId = id();

        CommandResult first = post(txId, debit(cash, USD, 10_00), credit(wallet, USD, 10_00));
        CommandResult second = post(txId, debit(cash, USD, 10_00), credit(wallet, USD, 10_00));

        assertThat(second.status()).isEqualTo(Status.DUPLICATE);
        assertThat(second.seq()).isEqualTo(first.seq());
        assertThat(balance(wallet, USD)).isEqualTo(10_00);
    }

    @Test
    void rejectsUnbalancedAndOverdrawingEntries() {
        String cash = open(AccountType.ASSET, true);
        String wallet = open(AccountType.LIABILITY, false);
        String other = open(AccountType.LIABILITY, false);

        CommandResult unbalanced = post(id(), debit(cash, USD, 10_00), credit(wallet, USD, 9_99));
        CommandResult overdraw = post(id(), debit(wallet, USD, 1), credit(other, USD, 1));
        CommandResult mixed = post(id(), debit(cash, USD, 10_00), credit(wallet, EUR, 10_00));

        assertThat(unbalanced.status()).isEqualTo(Status.REJECTED);
        assertThat(unbalanced.message()).contains("do not balance");
        assertThat(overdraw.status()).isEqualTo(Status.REJECTED);
        assertThat(overdraw.message()).contains("insufficient");
        assertThat(mixed.status()).isEqualTo(Status.REJECTED);
        CommandResult overflow = post(id(), debit(cash, USD, Long.MAX_VALUE), debit(cash, USD, 1),
                credit(wallet, USD, Long.MAX_VALUE), credit(wallet, USD, 1));
        assertThat(overflow.status()).isEqualTo(Status.REJECTED);
        assertThat(overflow.message()).contains("overflow");
        // Rejections are journaled for audit
        assertThat(journal.read(overdraw.seq(), 1).getFirst()).isInstanceOf(LedgerEvent.CommandRejected.class);
    }

    @Test
    void concurrentSubmissionsAreSerialisedWithoutLostUpdates() {
        String cash = open(AccountType.ASSET, true);
        String wallet = open(AccountType.LIABILITY, false);
        List<CompletableFuture<CommandResult>> futures = new ArrayList<>();
        for (int i = 0; i < 2_000; i++) {
            futures.add(engine.submit(new LedgerCommand.PostJournal(id(), null,
                    List.of(debit(cash, USD, 1), credit(wallet, USD, 1)))));
        }
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();

        assertThat(balance(wallet, USD)).isEqualTo(2_000);
    }

    @Test
    void replayIsIdempotentAndResetRebuildsIdenticalState() {
        String cash = open(AccountType.ASSET, true);
        String wallet = open(AccountType.LIABILITY, false);
        post(id(), debit(cash, GBP, 75_00), credit(wallet, GBP, 75_00));
        Map<Currency, Long> before = state.trialBalance();
        Account walletBefore = state.account(wallet).orElseThrow();

        CommandResult replay = engine.submit(new LedgerCommand.Replay(1, false)).join();
        assertThat(replay.message()).startsWith("applied=0 ");
        assertThat(state.account(wallet).orElseThrow()).isEqualTo(walletBefore);

        CommandResult rebuild = engine.submit(new LedgerCommand.Replay(1, true)).join();
        assertThat(rebuild.status()).isEqualTo(Status.ACCEPTED);
        assertThat(state.account(wallet).orElseThrow()).isEqualTo(walletBefore);
        assertThat(state.trialBalance()).isEqualTo(before);
    }

    private String open(AccountType type, boolean allowNegative) {
        String accountId = type.name().toLowerCase() + "-" + id();
        CommandResult result = engine.submit(new LedgerCommand.OpenAccount(accountId, type, allowNegative)).join();
        assertThat(result.status()).isEqualTo(Status.ACCEPTED);
        return accountId;
    }

    private CommandResult post(String txId, Posting... postings) {
        return engine.submit(new LedgerCommand.PostJournal(txId, "test", List.of(postings))).join();
    }

    private long balance(String accountId, Currency currency) {
        return state.account(accountId).orElseThrow().naturalBalance(currency);
    }

    private static Posting debit(String account, Currency currency, long amount) {
        return new Posting(account, currency, Direction.DEBIT, amount);
    }

    private static Posting credit(String account, Currency currency, long amount) {
        return new Posting(account, currency, Direction.CREDIT, amount);
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }
}
