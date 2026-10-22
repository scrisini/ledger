package com.offchain.ledger.service;

import com.lmax.disruptor.EventHandler;
import com.offchain.ledger.metrics.LedgerMetrics;
import com.offchain.ledger.model.Account;
import com.offchain.ledger.model.CommandResult;
import com.offchain.ledger.model.Currency;
import com.offchain.ledger.model.JournalEntry;
import com.offchain.ledger.model.LedgerCommand;
import com.offchain.ledger.model.LedgerEvent;
import com.offchain.ledger.model.Posting;
import com.offchain.ledger.model.Rejection;
import com.offchain.ledger.persistence.EventJournal;
import com.offchain.ledger.persistence.LedgerState;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * The single writer. Runs on one Disruptor thread, so validation, sequencing, journaling and
 * state application need no locks: decide → append to journal (write-ahead) → apply to state.
 *
 * <p>If applying to Hazelcast fails after the event was journaled, the processor marks state as
 * dirty and, before handling the next command, replays the journal from the last good sequence.
 * Because {@link LedgerState#apply} is idempotent this repairs state without double-posting.
 */
@Slf4j
@Component
public class LedgerProcessor implements EventHandler<CommandSlot> {

    private final EventJournal journal;
    private final LedgerState state;
    private final LedgerMetrics metrics;
    private final Clock clock;

    private long nextSeq = 1;
    private volatile long lastJournaledSeq;
    private boolean stateDirty;

    @Autowired
    public LedgerProcessor(EventJournal journal, LedgerState state, LedgerMetrics metrics, Clock clock) {
        this.journal = journal;
        this.state = state;
        this.metrics = metrics;
        this.clock = clock;
    }

    /** Brings Hazelcast up to date with the journal. Called once before the ring buffer starts. */
    void recover() {
        long last = journal.lastSeq();
        long from = Math.min(state.lastAppliedSeq(), last) + 1;
        log.info("Recovering ledger state: journal at seq {}, replaying from {}", last, from);
        CommandResult result = replay(from, false);
        log.info("Recovery complete: {}", result.message());
        nextSeq = last + 1;
        lastJournaledSeq = last;
    }

    public long lastJournaledSeq() {
        return lastJournaledSeq;
    }

    @Override
    public void onEvent(CommandSlot slot, long sequence, boolean endOfBatch) {
        try {
            if (stateDirty) {
                repairState();
            }
            slot.result = switch (slot.command) {
                case LedgerCommand.OpenAccount c -> openAccount(c);
                case LedgerCommand.PostJournal c -> postJournal(c);
                case LedgerCommand.Replay c -> replay(c.fromSeq(), c.resetState());
            };
        } catch (Throwable t) {
            log.error("Failed to process {}", slot.command, t);
            slot.error = t;
        }
    }

    private CommandResult openAccount(LedgerCommand.OpenAccount c) {
        String id = c.accountId();
        if (id == null || id.isBlank()) {
            return reject(String.valueOf(id), Rejection.INVALID, "accountId is required");
        }
        if (c.type() == null) {
            return reject(id, Rejection.INVALID, "account type is required");
        }
        if (state.account(id).isPresent()) {
            return reject(id, Rejection.CONFLICT, "account " + id + " already exists");
        }
        return commit(new LedgerEvent.AccountOpened(nextSeq, clock.millis(), id, c.type(), c.allowNegative()), id);
    }

    private CommandResult postJournal(LedgerCommand.PostJournal c) {
        if (c.txId() == null || c.txId().isBlank()) {
            return reject("", Rejection.INVALID, "txId is required");
        }
        Optional<Long> posted = state.postedSeq(c.txId());
        if (posted.isPresent()) {
            metrics.duplicate();
            return CommandResult.duplicate(posted.get(), c.txId());
        }
        Optional<Failure> failure = validate(c.postings());
        if (failure.isPresent()) {
            return reject(c.txId(), failure.get().rejection(), failure.get().reason());
        }
        String description = c.description() == null ? "" : c.description();
        CommandResult result = commit(new LedgerEvent.JournalPosted(nextSeq, clock.millis(), c.txId(), description, c.postings()), c.txId());
        for (Posting leg : c.postings()) {
            metrics.posting(leg.currency().code());
        }
        return result;
    }

    // ---- double-entry rules

    /**
     * Checks a journal entry against the rules of double-entry bookkeeping, in order:
     * <ol>
     *   <li>it has at least two legs, and each names an account, a currency, a side and a
     *       positive amount;</li>
     *   <li>in every currency, total debits equal total credits;</li>
     *   <li>every account it posts to exists, and none without an overdraft facility ends up below
     *       zero on its normal side.</li>
     * </ol>
     * Returns the first rule the entry breaks, or empty if it may be posted.
     */
    private Optional<Failure> validate(List<Posting> legs) {
        return everyLegIsComplete(legs)
                .or(() -> checkBalances(new JournalEntry(legs)));
    }

    private Optional<Failure> checkBalances(JournalEntry entry) {
        try {
            return debitsEqualCreditsInEveryCurrency(entry)
                    .or(() -> noAccountIsOverdrawn(entry));
        } catch (ArithmeticException e) {
            return invalid("amount overflow");
        }
    }

    private static Optional<Failure> everyLegIsComplete(List<Posting> legs) {
        if (legs == null || legs.size() < 2) {
            return invalid("a journal entry needs at least two postings");
        }
        for (Posting leg : legs) {
            if (leg == null || leg.accountId() == null || leg.currency() == null || leg.direction() == null) {
                return invalid("posting is missing accountId, currency or direction");
            }
            if (leg.amount() <= 0) {
                return invalid("posting amounts must be positive");
            }
        }
        return Optional.empty();
    }

    private static Optional<Failure> debitsEqualCreditsInEveryCurrency(JournalEntry entry) {
        for (Currency currency : entry.currencies()) {
            long debits = entry.totalDebits(currency);
            long credits = entry.totalCredits(currency);
            if (debits != credits) {
                return invalid("debits and credits do not balance for " + currency + " (net " + (debits - credits) + ")");
            }
        }
        return Optional.empty();
    }

    private Optional<Failure> noAccountIsOverdrawn(JournalEntry entry) {
        for (String accountId : entry.accounts()) {
            Optional<Account> account = state.account(accountId);
            if (account.isEmpty()) {
                return invalid("unknown account " + accountId);
            }
            for (Currency currency : entry.currenciesPostedTo(accountId)) {
                long netChange = entry.netChange(accountId, currency);
                if (account.get().wouldBeOverdrawnBy(currency, netChange)) {
                    return conflict("insufficient " + currency + " balance on " + accountId);
                }
            }
        }
        return Optional.empty();
    }

    /** Why a command was rejected: a malformed command, or one that conflicts with current state. */
    private record Failure(Rejection rejection, String reason) {
    }

    private static Optional<Failure> invalid(String reason) {
        return Optional.of(new Failure(Rejection.INVALID, reason));
    }

    private static Optional<Failure> conflict(String reason) {
        return Optional.of(new Failure(Rejection.CONFLICT, reason));
    }

    private CommandResult reject(String reference, Rejection rejection, String reason) {
        LedgerEvent.CommandRejected event = new LedgerEvent.CommandRejected(nextSeq, clock.millis(), reference, reason);
        commit(event, reference);
        return CommandResult.rejected(event.seq(), reference, rejection, reason);
    }

    /** Write-ahead: the event is durable in the journal before it is visible in state. */
    private CommandResult commit(LedgerEvent event, String reference) {
        journal.append(event);
        nextSeq++;
        lastJournaledSeq = event.seq();
        metrics.event(event.type());
        try {
            state.apply(event);
        } catch (RuntimeException e) {
            stateDirty = true;
            log.error("Event {} journaled but not applied; state will be repaired from the journal", event.seq(), e);
        }
        return CommandResult.accepted(event.seq(), reference);
    }

    private void repairState() {
        long from = state.lastAppliedSeq() + 1;
        log.warn("Repairing ledger state from seq {}", from);
        replay(from, false);
        stateDirty = false;
    }

    private CommandResult replay(long fromSeq, boolean resetState) {
        if (resetState) {
            if (fromSeq > 1) {
                return CommandResult.rejected(0, "replay", Rejection.INVALID, "a state reset must replay from seq 1");
            }
            log.warn("Resetting ledger state before replay");
            state.reset();
        }
        ReplayCount count = metrics.replay().time(() -> applyJournalFrom(Math.max(fromSeq, 1)));
        metrics.replayed(count.applied, count.skipped);
        return CommandResult.accepted(lastJournaledSeq, "replay", count.toString());
    }

    private ReplayCount applyJournalFrom(long fromSeq) {
        ReplayCount count = new ReplayCount();
        journal.forEach(fromSeq, event -> count.add(state.apply(event)));
        return count;
    }

    /** Events a replay applied, and those it skipped because state already had them. */
    private static final class ReplayCount {
        long applied;
        long skipped;

        void add(boolean changedState) {
            if (changedState) {
                applied++;
            } else {
                skipped++;
            }
        }

        @Override
        public String toString() {
            return "applied=" + applied + " skipped=" + skipped;
        }
    }
}
