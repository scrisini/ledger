package com.offchain.ledger.engine;

import com.lmax.disruptor.EventHandler;
import com.offchain.ledger.command.CommandResult;
import com.offchain.ledger.command.LedgerCommand;
import com.offchain.ledger.domain.Account;
import com.offchain.ledger.domain.Posting;
import com.offchain.ledger.domain.Postings;
import com.offchain.ledger.event.LedgerEvent;
import com.offchain.ledger.journal.EventJournal;
import com.offchain.ledger.metrics.LedgerMetrics;
import com.offchain.ledger.state.LedgerState;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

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

    private long nextSeq = 1;
    private volatile long lastJournaledSeq;
    private boolean stateDirty;

    @Autowired
    public LedgerProcessor(EventJournal journal, LedgerState state, LedgerMetrics metrics) {
        this.journal = journal;
        this.state = state;
        this.metrics = metrics;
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
            return reject(String.valueOf(id), "accountId is required");
        }
        if (c.type() == null) {
            return reject(id, "account type is required");
        }
        if (state.account(id).isPresent()) {
            return reject(id, "account already exists");
        }
        return commit(new LedgerEvent.AccountOpened(nextSeq, System.currentTimeMillis(), id, c.type(), c.allowNegative()), id);
    }

    private CommandResult postJournal(LedgerCommand.PostJournal c) {
        if (c.txId() == null || c.txId().isBlank()) {
            return reject("", "txId is required");
        }
        Optional<Long> posted = state.postedSeq(c.txId());
        if (posted.isPresent()) {
            metrics.duplicate();
            return CommandResult.duplicate(posted.get(), c.txId());
        }
        String error = validate(c.postings());
        if (error != null) {
            return reject(c.txId(), error);
        }
        String description = c.description() == null ? "" : c.description();
        CommandResult result = commit(new LedgerEvent.JournalPosted(nextSeq, System.currentTimeMillis(), c.txId(), description, c.postings()), c.txId());
        for (Posting p : c.postings()) {
            metrics.posting(p.currency());
        }
        return result;
    }

    /**
     * Double-entry and balance checks using overflow-checked {@code long} arithmetic only.
     * Returns an error message, or null if the entry is valid.
     */
    private String validate(List<Posting> postings) {
        if (postings == null || postings.size() < 2) {
            return "a journal entry needs at least two postings";
        }
        int n = postings.size();
        for (int i = 0; i < n; i++) {
            Posting p = postings.get(i);
            if (p == null || p.accountId() == null || p.direction() == null || p.currency() == null) {
                return "posting is missing accountId, currency or direction";
            }
            if (!Postings.isValidCurrency(p.currency())) {
                return "invalid currency code " + p.currency();
            }
            if (p.amount() <= 0) {
                return "posting amounts must be positive";
            }
        }
        try {
            for (int i = 0; i < n; i++) {
                String currency = postings.get(i).currency();
                if (Postings.seenCurrencyBefore(postings, i, currency)) {
                    continue;
                }
                long net = Postings.net(postings, null, currency);
                if (net != 0L) {
                    return "debits and credits do not balance for " + currency + " (net " + net + ")";
                }
            }
            for (int i = 0; i < n; i++) {
                String accountId = postings.get(i).accountId();
                if (Postings.seenAccountBefore(postings, i, accountId)) {
                    continue;
                }
                Optional<Account> loaded = state.account(accountId);
                if (loaded.isEmpty()) {
                    return "unknown account " + accountId;
                }
                Account account = loaded.get();
                for (int j = i; j < n; j++) {
                    Posting leg = postings.get(j);
                    if (!leg.accountId().equals(accountId) || Postings.seenLegBefore(postings, j, accountId, leg.currency())) {
                        continue;
                    }
                    long after = Math.addExact(account.signedBalance(leg.currency()), Postings.net(postings, accountId, leg.currency()));
                    if (!account.allowNegative() && account.type().toNatural(after) < 0L) {
                        return "insufficient " + leg.currency() + " balance on " + accountId;
                    }
                }
            }
        } catch (ArithmeticException e) {
            return "amount overflow";
        }
        return null;
    }

    private CommandResult reject(String reference, String reason) {
        LedgerEvent.CommandRejected event = new LedgerEvent.CommandRejected(nextSeq, System.currentTimeMillis(), reference, reason);
        commit(event, reference);
        return CommandResult.rejected(event.seq(), reference, reason);
    }

    /** Write-ahead: the event is durable in the journal before it is visible in state. */
    private CommandResult commit(LedgerEvent event, String reference) {
        long t0 = System.nanoTime();
        journal.append(event);
        long t1 = System.nanoTime();
        metrics.recordJournalAppend(t1 - t0);
        nextSeq++;
        lastJournaledSeq = event.seq();
        metrics.event(event.type());
        try {
            state.apply(event);
            metrics.recordStateApply(System.nanoTime() - t1);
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
                return CommandResult.rejected(0, "replay", "a state reset must replay from seq 1");
            }
            log.warn("Resetting ledger state before replay");
            state.reset();
        }
        long t0 = System.nanoTime();
        long[] counts = new long[2];
        journal.forEach(Math.max(fromSeq, 1), event -> counts[state.apply(event) ? 0 : 1]++);
        metrics.recordReplay(System.nanoTime() - t0, counts[0], counts[1]);
        return new CommandResult(CommandResult.Status.ACCEPTED, lastJournaledSeq, "replay",
                "applied=" + counts[0] + " skipped=" + counts[1]);
    }
}
