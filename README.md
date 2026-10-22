# offchain-ledger

Double-entry, multi-currency ledger on Micronaut 4 (Java 21).

| Concern | Technology |
|---|---|
| Dependency injection | Spring annotations (`@Service`, `@Component`, `@Autowired`, `@Configuration`, `@Bean`, `@Value`) compiled into Micronaut bean definitions by **micronaut-spring** — no Spring runtime container |
| Event processing | **LMAX Disruptor** ring buffer, single-writer processor |
| Event log | **Chronicle Queue** — append-only, memory-mapped files under `data/journal` |
| Balance state | **Hazelcast** `IMap`s, backed up across cluster members |
| Metrics | **Micrometer** (`io.micrometer`), exposed at `/metrics` and `/prometheus` |
| Logging | **Lombok** `@Slf4j` over SLF4J/Logback |

## Flow

```
HTTP threads ──tryPublish──▶ [ Disruptor ring buffer ] ──▶ LedgerProcessor ──▶ ReplyHandler
                                                         (single writer)       (completes futures,
                                                          1. validate           records latency)
                                                          2. append to Chronicle (write-ahead)
                                                          3. apply to Hazelcast
```

* All mutations go through one thread, so there are no locks or lost updates.
* An event is in the journal **before** it changes state. If the Hazelcast write fails, state is
  repaired from the journal before the next command runs.
* **Idempotent replay:** every event has a gap-free `seq`, and each account stores the `seq` of the
  last event applied to it. Replaying any range of the journal skips what has already been applied.
* **Idempotent commands:** a `txId` that was already posted returns `DUPLICATE` with the original `seq`.
* On startup the journal is replayed into Hazelcast. If the whole cluster was lost, state is rebuilt entirely
  from the journal.

## Double-entry rules

* Balances are stored per account, per currency, as signed `debits − credits` in **minor units** (`long`).
  All money math uses integers: no `double`/`float`/`BigDecimal`. Every add or negate goes through
  `Math.addExact`/`negateExact`, so an overflow rejects the entry instead of silently wrapping around.
* Balances are held in parallel `String[]`/`long[]` arrays sorted by currency, looked up with a binary search.
  Validation scans the entry's postings directly instead of grouping them into `HashMap<String, Long>`,
  so the processing path never boxes a number.
* An entry needs at least 2 postings, and for each currency the debits must equal the credits. A
  single entry can span currencies, e.g. an FX trade with 4 legs.
* Account types `ASSET`/`EXPENSE` are debit-normal; `LIABILITY`/`EQUITY`/`INCOME` are credit-normal.
  The API reports balances on the natural side of the account.
* Unless `allowNegative` is set, a posting that takes an account's natural balance below zero is rejected.
* Rejections are journaled too (`CommandRejected`) for audit.
* `GET /ledger/trial-balance` must report every currency at net 0.

## Run

```bash
./gradlew run                                   # or:
./gradlew shadowJar && java -jar build/libs/offchain-ledger-0.1.0-all.jar
./gradlew test
```

The JVM `--add-opens/--add-exports` flags that Chronicle and Hazelcast need are set for `run`/`test`,
and are written into the jar manifest so `java -jar` needs no extra flags.

## API

```bash
H='Content-Type: application/json'
curl -H "$H" -d '{"accountId":"cash","type":"ASSET","allowNegative":true}' localhost:8080/accounts
curl -H "$H" -d '{"accountId":"alice","type":"LIABILITY"}' localhost:8080/accounts

# two-leg convenience
curl -H "$H" -d '{"txId":"dep-1","debitAccount":"cash","creditAccount":"alice","currency":"USD","amount":10000}' \
  localhost:8080/ledger/transfers

# general n-leg journal entry (FX: alice sells 100.00 USD for 92.00 EUR)
curl -H "$H" localhost:8080/ledger/journal-entries -d '{"txId":"fx-1","postings":[
  {"accountId":"alice","currency":"USD","direction":"DEBIT","amount":10000},
  {"accountId":"cash","currency":"USD","direction":"CREDIT","amount":10000},
  {"accountId":"cash","currency":"EUR","direction":"DEBIT","amount":9200},
  {"accountId":"alice","currency":"EUR","direction":"CREDIT","amount":9200}]}'

curl localhost:8080/accounts/alice
curl localhost:8080/ledger/trial-balance
curl 'localhost:8080/events?fromSeq=1&limit=100'            # review the journal
curl -X POST 'localhost:8080/events/replay?fromSeq=1'        # idempotent replay (skips applied events)
curl -X POST 'localhost:8080/events/replay?reset=true'       # wipe Hazelcast state and rebuild from the journal
```

Responses: `201 ACCEPTED`, `200 DUPLICATE`, `422 REJECTED`, `503` when the ring buffer is full.

## Metrics

| Meter | Type |
|---|---|
| `ledger.command.latency{command,status}` | timer (p50/p99/p99.9 + histogram), from publish to reply |
| `ledger.journal.append` | timer, Chronicle append |
| `ledger.state.apply` | timer, Hazelcast apply |
| `ledger.replay` | timer |
| `ledger.events{type}` | counter |
| `ledger.postings{currency}` | counter |
| `ledger.commands.duplicate`, `ledger.commands.backpressure` | counters |
| `ledger.replay.events{outcome=applied/skipped}` | counter |
| `ledger.ringbuffer.remaining`, `ledger.journal.seq` | gauges |

## Configuration (`application.yml`)

| Property | Env | Default |
|---|---|---|
| `ledger.journal.path` | `LEDGER_JOURNAL_PATH` | `data/journal` |
| `ledger.disruptor.ring-size` | | `65536` |
| `ledger.disruptor.wait-strategy` | `LEDGER_WAIT_STRATEGY` | `sleeping` (`busy-spin`/`yielding` give the lowest latency on dedicated cores) |
| `ledger.hazelcast.members` | `LEDGER_HAZELCAST_MEMBERS` | empty = standalone member |
| `ledger.hazelcast.backup-count` | | `1` |

## Deployment notes

* **Run only one writer.** Each node has its own processor and journal. Hazelcast shares state across nodes,
  but more than one active writer would create conflicting sequences. Run active/passive. For failover,
  put the journal on replicated storage (or use Chronicle Queue Enterprise replication) so the standby can
  take over from the same journal.
* The journal is memory-mapped, and the OS flushes it to disk asynchronously. A process crash loses
  nothing; losing power can lose the last writes that hadn't been flushed yet.
