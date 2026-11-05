# offchain-ledger

Double-entry, multi-currency ledger with an event-sourced journal. Every account movement is a
balanced journal entry; every change is recorded as an event in a memory-mapped journal, and
balances in Hazelcast are rebuilt from it idempotently.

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
* On startup the journal is replayed into Hazelcast. If the whole cluster was lost, state is
  rebuilt entirely from the journal.

New to the codebase? Start with the [Design guide](#design-guide): the decisions and patterns,
what each package is for, and why.

**Stack:** Java 25 · Micronaut 5.2.3 (beans declared with Spring annotations via micronaut-spring) ·
Gradle (wrapper) · Lombok · LMAX Disruptor · Chronicle Queue · Hazelcast · Micrometer

## Double-entry rules

* Balances are stored per account, per currency, as signed `debits − credits` in **minor units**
  (`long`). All money math uses integers: no `double`/`float`/`BigDecimal`. Every add or negate
  goes through `Math.addExact`/`negateExact`, so an overflow rejects the entry instead of silently
  wrapping around.
* An entry needs at least 2 postings, and for each currency the debits must equal the credits. A
  single entry can span currencies, e.g. an FX trade with 4 legs.
* Account types `ASSET`/`EXPENSE` are debit-normal; `LIABILITY`/`EQUITY`/`INCOME` are credit-normal.
  The API reports balances on the natural side of the account.
* Unless `allowNegative` is set, a posting that takes an account's natural balance below zero is
  rejected.
* Rejections are journaled too (`CommandRejected`) for audit.
* `GET /api/v1/trial-balance` must report every currency at net 0.

## Running locally

### Prerequisites

| Requirement | Why | Notes |
|---|---|---|
| **JDK 17+** | Launches the Gradle wrapper | Gradle then runs its daemon and compiles on **JDK 25**, which it downloads automatically if it isn't installed. |
| **Free ports** 8080, 5701 | The app and its embedded Hazelcast member | Change with `SERVER_PORT` and `LEDGER_HAZELCAST_PORT`. |
| **Writable `data/`** | The Chronicle journal | Change with `LEDGER_JOURNAL_PATH`. |
| `curl`, `bash` | Helper script | Preinstalled on macOS and most Linux distributions. |

No Docker is needed: Hazelcast runs embedded in the app, and the journal is a local directory.

### Quick start

```bash
scripts/dev.sh hooks     # once per clone: check commit messages before each commit
scripts/dev.sh check     # verify the prerequisites above
scripts/dev.sh run       # start the app (Ctrl-C to stop)
scripts/dev.sh status    # in another terminal
```

### `scripts/dev.sh`

| Command | What it does |
|---|---|
| `check` | Checks Java, free ports, the outbound proxy and external hosts |
| `infra` | Starts `docker-compose.yml` dependencies, if any (none today) |
| `run [args…]` | `check` + `infra`, then `./gradlew run`; extra args are Micronaut `--key=value` properties |
| `status` | Shows app and dependency health |
| `test` | Runs the test suite |
| `stop` | Stops dependencies; data is kept |
| `reset [--yes]` | Removes dependency containers **and their data** (asks first) |
| `hooks` | Installs the commit-message hook |

### Without the script

```bash
./gradlew run
./gradlew test
./gradlew shadowJar && java -jar build/libs/offchain-ledger-0.0.1-SNAPSHOT-all.jar
./gradlew jmh            # microbenchmarks (several minutes); results in build/results/jmh/results.txt
```

The JVM `--add-opens`/`--add-exports` and `--enable-native-access` flags that Chronicle and
Hazelcast need are set for `run`/`test`, and written into the jar manifest, so `java -jar` needs no
extra flags. The manifest can't carry `--sun-misc-unsafe-memory-access=allow`, so `java -jar` prints
a one-time `sun.misc.Unsafe` warning (from jffi, used by Chronicle) unless you pass it.

### Troubleshooting

- **`port 8080 is in use`**: another copy may be running (for example from your IDE); stop it or
  set `SERVER_PORT`.
- **`Dependency requires at least JVM runtime version 25`**: the Gradle daemon must run on JDK 25.
  `gradle/gradle-daemon-jvm.properties` makes Gradle pick or download one. If you run a
  system-wide `gradle` instead of `./gradlew`, it may ignore that file.
- **`IllegalArgumentException: ledger.… must …` at startup**: a setting failed validation; the
  message names the setting.
- **Balances look wrong after changing `Account` or restoring a backup**: rebuild state from the
  journal with `curl -X POST 'localhost:8080/api/v1/events/replay?reset=true'`.

## REST API

| Method | Path | Description |
|---|---|---|
| POST | `/api/v1/accounts` | Open an account: `{"accountId", "type", "allowNegative"}` |
| GET | `/api/v1/accounts/{accountId}` | Balances by currency, on the account's natural side |
| POST | `/api/v1/journal-entries` | Post an n-leg entry: `{"txId", "description", "postings": [...]}` |
| POST | `/api/v1/transfers` | Two-leg shortcut: `{"txId", "debitAccount", "creditAccount", "currency", "amount"}` |
| GET | `/api/v1/trial-balance` | Net per currency across all accounts; `balanced` must be true |
| GET | `/api/v1/events?fromSeq=1&limit=100` | Review the journal (limit ≤ 10 000) |
| POST | `/api/v1/events/replay?fromSeq=1` | Idempotent replay; already-applied events are skipped |
| POST | `/api/v1/events/replay?reset=true` | Wipe Hazelcast state and rebuild it from the journal |
| GET | `/health` | Health, including `hazelcast` and `journal` |
| GET | `/metrics`, `/prometheus` | Micrometer meters |

| Outcome | Status |
|---|---|
| Accepted | `201` with `{"status": "ACCEPTED", "seq", "reference"}` |
| `txId` already posted | `200` with `{"status": "DUPLICATE", "seq"}` (the original seq) |
| Invalid input, unbalanced entry, unknown account in a posting | `400` |
| Unknown account on `GET` | `404` |
| Account already exists, insufficient funds | `409` |
| Ring buffer full, or not completed within `ledger.command-timeout` | `503` (retrying with the same `txId` is safe) |

Errors are returned as RFC 9457 problem details (`application/problem+json`). Rejections also
carry the `reference` and the `seq` of the journaled `CommandRejected` event. Every response has
an `X-Request-Id` header (the caller's, if it sent a safe one, otherwise generated), and error
bodies repeat it as `requestId`, so a caller can quote it to support:

```json
{"type": "about:blank", "title": "Conflict", "status": 409,
 "detail": "insufficient USD balance on alice", "instance": "/api/v1/transfers",
 "requestId": "3f9c2e1a-…", "reference": "tx-42", "seq": 17}
```

```bash
H='Content-Type: application/json'
curl -H "$H" -d '{"accountId":"cash","type":"ASSET","allowNegative":true}' localhost:8080/api/v1/accounts
curl -H "$H" -d '{"accountId":"alice","type":"LIABILITY"}' localhost:8080/api/v1/accounts
curl -H "$H" -d '{"txId":"dep-1","debitAccount":"cash","creditAccount":"alice","currency":"USD","amount":10000}' \
  localhost:8080/api/v1/transfers

# FX: alice sells 100.00 USD for 92.00 EUR
curl -H "$H" localhost:8080/api/v1/journal-entries -d '{"txId":"fx-1","postings":[
  {"accountId":"alice","currency":"USD","direction":"DEBIT","amount":10000},
  {"accountId":"cash","currency":"USD","direction":"CREDIT","amount":10000},
  {"accountId":"cash","currency":"EUR","direction":"DEBIT","amount":9200},
  {"accountId":"alice","currency":"EUR","direction":"CREDIT","amount":9200}]}'

curl localhost:8080/api/v1/accounts/alice
```

## Configuration

Every setting is bound to `LedgerProperties` and validated at startup; an invalid value stops the
app with a message naming the setting.

| Property | Env | Default |
|---|---|---|
| `ledger.instance` | `LEDGER_INSTANCE` | `default` (marker for this process) |
| `ledger.command-timeout` | `LEDGER_COMMAND_TIMEOUT` | `5s` |
| `ledger.journal.path` | `LEDGER_JOURNAL_PATH` | `data/journal` |
| `ledger.disruptor.ring-size` | `LEDGER_RING_SIZE` | `65536` (power of two) |
| `ledger.disruptor.wait-strategy` | `LEDGER_WAIT_STRATEGY` | `SLEEPING` (`BUSY_SPIN`/`YIELDING` give the lowest latency on dedicated cores; `BLOCKING`) |
| `ledger.disruptor.drain-timeout` | `LEDGER_DRAIN_TIMEOUT` | `10s` (shutdown: wait for queued commands) |
| `ledger.hazelcast.cluster-name` | `LEDGER_HAZELCAST_CLUSTER_NAME` | `offchain-ledger` |
| `ledger.hazelcast.port` | `LEDGER_HAZELCAST_PORT` | `5701` |
| `ledger.hazelcast.members` | `LEDGER_HAZELCAST_MEMBERS` | empty = standalone; else comma-separated `host[:port]` |
| `ledger.hazelcast.backup-count` | `LEDGER_HAZELCAST_BACKUP_COUNT` | `1` (0–6) |
| `ledger.hazelcast.operation-timeout` | `LEDGER_HAZELCAST_OPERATION_TIMEOUT` | `10s` |
| `ledger.hazelcast.shutdown-timeout` | `LEDGER_HAZELCAST_SHUTDOWN_TIMEOUT` | `10s` (shutdown: wait to hand partitions to other members; at least `1s`) |
| `ledger.outbound-proxy.type` | `LEDGER_PROXY_TYPE` | `HTTP` (or `SOCKS`) |
| `ledger.outbound-proxy.host` | `LEDGER_PROXY_HOST` | blank (connect directly) |
| `ledger.outbound-proxy.port` | `LEDGER_PROXY_PORT` | `8888` |
| `micronaut.server.port` | `SERVER_PORT` | `8080` |
| `micronaut.lifecycle.graceful-shutdown.grace-period` | `LEDGER_SHUTDOWN_GRACE_PERIOD` | `15s` (shutdown: wait for HTTP requests; keep it above `ledger.command-timeout`) |
| log format | `LEDGER_LOG_FORMAT` | `text`; `json` for ECS JSON in production (see [Logging and support](#logging-and-support)) |
| log environment label | `LEDGER_ENVIRONMENT` | `local`; written as `service.environment` in JSON logs |

### Outbound proxy

The ledger currently makes **no connections to external hosts**, so the proxy settings have no
effect yet. Hazelcast members are internal peers on the same network and are not proxied. Any
external client added later must go through `LEDGER_PROXY_HOST` when it is set (HTTP `CONNECT`,
e.g. tinyproxy, or SOCKS5), and fail closed: the service refuses to start rather than connect
directly. Destinations the proxy must allow:

| Destination | Port |
|---|---|
| none | — |

## Logging and support

Logs are built for production support and log processors (ELK, Splunk, New Relic):

- **Every operational event has a stable code**, such as `LEDGER-3001`, with an SOP in
  [`docs/runbook.md`](docs/runbook.md). The runbook also shows how to find lines in Kibana, Splunk
  and New Relic.
- **JSON in production** (`LEDGER_LOG_FORMAT=json`): one Elastic Common Schema object per line.
  Coded lines carry `event.code`, `event.reference` (the SOP link) and `ledger.*` details. Request
  lines carry `http.request.id`; errors carry `error.type`, `error.message` and `error.stack_trace`.
- **One id per request:** `X-Request-Id` follows a command from the caller's error response,
  through the ledger's own threads, to every log line it caused.

```json
{"@timestamp":"2026-10-22T11:11:49.965Z","log.level":"INFO",
 "message":"[LEDGER-2001] Command rejected by a ledger rule; journaled as CommandRejected and nothing was posted",
 "service.name":"offchain-ledger","service.environment":"staging","process.thread.name":"ledger-processor",
 "http.request.id":"ticket-4711","event.code":"LEDGER-2001","event.reference":"docs/runbook.md#ledger-2001",
 "ledger.reference":"pay-1","ledger.seq":3,"ledger.rejection":"CONFLICT","ledger.reason":"insufficient USD balance on alice"}
```

| Code range | Area |
|---|---|
| `LEDGER-1xxx` | Lifecycle: journal, Hazelcast, recovery, startup and shutdown |
| `LEDGER-2xxx` | Commands: rejections, duplicates, capacity, timeouts |
| `LEDGER-3xxx` | Journal and state: apply failures, repair, replays, unexpected failures |

## Metrics

| Meter | Type | Tags |
|---|---|---|
| `http.server.requests` | timer, p50/p95/p99 | `method`, `uri`, `status`, `exception` |
| `ledger.command.latency` | timer, p50/p95/p99/p99.9 + histogram; publish to reply | `command`, `status` |
| `ledger.journal.append` | timer, Chronicle append | `outcome` |
| `ledger.journal.read` | timer, Chronicle read (replay, review, last seq) | `outcome` |
| `ledger.journal.events.read` | counter | |
| `ledger.state.read` | timer, Hazelcast read | `outcome` |
| `ledger.state.apply` | timer, Hazelcast write (one event, or a reset) | `outcome` |
| `ledger.replay` | timer, journal replay into Hazelcast | `outcome` |
| `ledger.replay.events` | counter | `result` (`applied`, `skipped`) |
| `ledger.events` | counter | `type` |
| `ledger.postings` | counter | `currency` |
| `ledger.commands.duplicate`, `ledger.commands.backpressure`, `ledger.commands.timeout` | counters | |
| `ledger.ringbuffer.remaining`, `ledger.journal.seq` | gauges | |

## Data schema

**Journal** (`ledger.journal.path`): Chronicle Queue, one memory-mapped file per day. Each excerpt
is one event in `EventCodec`'s versioned binary format: version byte, kind byte, `seq` (long),
timestamp in ms (long), then:

| Kind | Fields |
|---|---|
| `1` AccountOpened | accountId, account type, allowNegative |
| `2` JournalPosted | txId, description, posting count, then per posting: accountId, currency, direction, amount (long) |
| `3` CommandRejected | reference (txId or accountId), reason |

**Hazelcast maps:**

| Map | Key → value |
|---|---|
| `ledger-accounts` | accountId → `Account` (type, allowNegative, currencies sorted with `long` balances, lastAppliedSeq) |
| `ledger-tx-index` | txId → seq at which it was posted |
| `ledger-meta` | `lastAppliedSeq` → highest seq applied |

## Design guide

This section explains **why** the ledger is built the way it is, for engineers learning the
fundamentals. Each decision names the pattern, the problem it solves, where to find it in the
code, and what it costs. Nothing here is free: every decision trades one property for another.

### The big picture

```mermaid
flowchart LR
    subgraph write ["Write side (commands)"]
        C[HTTP request threads] -- tryPublish --> RB[(Disruptor<br/>ring buffer)]
        RB --> P["LedgerProcessor<br/>(single writer)"]
        P -- "1. append" --> J[(Chronicle journal<br/>source of truth)]
        P -- "2. apply" --> H[(Hazelcast state<br/>derived view)]
        P --> R[ReplyHandler] -- complete future --> C
    end
    subgraph read ["Read side (queries)"]
        Q[HTTP request threads] -- get --> H
        Q -- scan --> J
    end
```

Commands (open an account, post an entry) take the write path. Queries (balances, trial balance,
the event log) read directly. The two sides never block each other.

### Design decisions

**1. Event sourcing: the journal is the truth, state is derived**
- *Problem:* a ledger must be auditable and recoverable. "What was the balance, and why?" must
  always have an answer.
- *Decision:* every change is recorded as an immutable event (`AccountOpened`, `JournalPosted`,
  `CommandRejected`) in an append-only journal. Balances in Hazelcast are a *projection*: they
  can be thrown away and rebuilt by replaying the journal (`POST /api/v1/events/replay?reset=true`).
- *Where:* `persistence/EventJournal`, `persistence/LedgerState`, `model/LedgerEvent`.
- *Cost:* replay takes time as the journal grows; production systems add snapshots.

**2. Write-ahead logging**
- *Problem:* if the process crashes halfway through an update, state must not be half-applied.
- *Decision:* an event is appended to the journal *before* it touches state. If the state write
  fails, the processor replays from the journal before handling the next command (`repairState`).
- *Where:* `LedgerProcessor.commit`.

**3. Single writer principle**
- *Problem:* many threads updating the same balances need locks, and locks under contention are
  slow and easy to get wrong (deadlocks, lost updates).
- *Decision:* exactly **one thread** validates and applies every command. Any number of threads may
  submit, but only one writes. No locks, no races, and a total order of events for free.
- *Where:* `LedgerProcessor` (the writer), `LedgerEngine` (how commands get to it).
- *Cost:* throughput is capped by one core; it scales up (a faster core), not out (more nodes).
  It's the same reason only one node may write (see Deployment notes).

**4. The Disruptor (a lock-free ring buffer)**
- *Problem:* handing work from many threads to one thread through a normal queue allocates
  objects and contends on locks.
- *Decision:* LMAX Disruptor: a fixed ring of **pre-allocated** slots (`CommandSlot`) that are
  reused forever, so there's no allocation and no garbage per command. Producers claim slots with
  atomic sequence numbers; consumers follow in a pipeline (processor, then reply handler).
- *Where:* `LedgerEngine.start`, `CommandSlot`, `ReplyHandler`.
- *Pattern:* producer–consumer pipeline, *object pool*. The idea of designing with the hardware's
  behaviour in mind (caches, cores, memory) is called *mechanical sympathy*.

**5. CQRS: separate the write path from the read path**
- *Decision:* writes are commands through the single writer; reads go straight to Hazelcast.
  A slow balance query can never delay a payment, and reads scale with Hazelcast.
- *Where:* `web/*Controller` call `LedgerEngine.execute` for writes and `LedgerState` for reads.
- *Cost:* a read can't see a command that is still in the pipeline. A command's response is only
  sent after it has been applied, so anything read after that response includes it.

**6. Idempotency at two levels**
- *Problem:* networks retry. The same payment must never post twice, and replaying the journal
  must never double-count.
- *Decision:* (a) each `txId` is recorded, and a repeat returns `DUPLICATE` with the original
  `seq`; (b) each account stores the `seq` of the last event applied to it, so applying an old
  event again is a no-op.
- *Where:* `LedgerState.postedSeq`, `Account.lastAppliedSeq`, `LedgerState.postJournal`.

**7. Money as integers (fixed-point)**
- *Problem:* `double` cannot represent 0.10 exactly; rounding errors in money are bugs.
  `BigDecimal` is exact but allocates on every operation.
- *Decision:* amounts are `long` minor units (cents, satoshis). Every add is `Math.addExact`, so
  an overflow is rejected instead of silently wrapping to a wrong number.
- *Where:* `model/Account`, `model/JournalEntry`, `model/AccountType.toNatural`.

**8. Immutable models: records, sealed interfaces, exhaustive `switch`**
- *Decision:* commands, events and results are Java `record`s (immutable, value equality) grouped
  in `sealed` interfaces. A `switch` over a sealed type must handle every case, so adding a new
  event type is a **compile error** everywhere it isn't handled yet.
- *Where:* `model/LedgerCommand`, `model/LedgerEvent`, `LedgerProcessor.onEvent`.
- *Pattern:* *command* (a request as an object), algebraic data types.

**9. Dependency injection through the constructor, resolved at compile time**
- *Decision:* every class receives what it needs through its constructor and never creates its
  own collaborators. Beans use familiar Spring annotations (`@Service`, `@Component`), but
  Micronaut wires them **at compile time**: no reflection, fast startup (about 1 s), and a missing
  bean is a build error, not a production surprise.
- *Why it matters for learning:* constructor injection makes dependencies visible and lets tests
  pass in fakes (see decision 12).

**10. Configuration as a validated, immutable record**
- *Decision:* all settings bind to `LedgerProperties` and are checked in its constructor. A ring
  size that isn't a power of two stops the app at startup with a message naming the setting.
- *Principle:* **fail fast**. A config error found at 3 a.m. under load is far more expensive than
  one found at startup.

**11. Domain exceptions, translated at the edge**
- *Decision:* services throw meaningful exceptions (`CommandRejectedException`,
  `AccountNotFoundException`); only `web/ApiExceptionHandler` knows about HTTP and turns them into
  RFC 9457 problem details (400, 404, 409, 503).
- *Why:* business logic stays free of HTTP, and every error has one consistent shape.

**12. Abstract time: `Clock` and `Ticker`**
- *Problem:* code that calls `System.currentTimeMillis()` or `System.nanoTime()` directly can't be
  tested deterministically.
- *Decision:* inject `Clock` for timestamps and `Ticker` for durations. Tests substitute a fixed
  clock (`ClockTest`) and a hand-advanced ticker (`LatencyTimerTest`) and assert exact values.
- *Pattern:* *dependency inversion*: depend on a small interface, not a concrete static call.

**13. Execute-around for measurement (`LatencyTimer`)**
- *Decision:* timing logic is written once; callers pass the work in:
  `metrics.stateRead().time(() -> map.get(key))`. The wrapper starts the clock, runs the call,
  records success or error, and rethrows.
- *Pattern:* *execute-around* (also called *around advice*); a cousin of the *decorator*.
- *Cost, measured:* see `src/jmh`. Timing costs about 90 ns per call in both styles, and the
  lambda is *usually*, not always, optimised away (24 B/op in one benchmark fork).

**14. Backpressure and timeouts**
- *Decision:* if the ring buffer is full, the request fails fast with 503 instead of queueing
  forever (`tryPublishEvent`). Every request is bounded by `ledger.command-timeout`.
- *Why:* an overloaded system should say "not now" quickly rather than slowly fall over.

**15. An explicit, versioned binary format**
- *Decision:* `EventCodec` writes each event field by field, after a version byte. It's fast, has
  no reflection, and the on-disk format is visible in one file.
- *Rule:* never change an existing layout; add a new version and keep reading old ones. Data
  outlives code.

**16. Speak the language of the domain**
- *Problem:* code full of `String currency`, index loops and "seen before" checks is correct but
  hides the business rules. An accountant reviewing it can't tell which rule is which.
- *Decision:* name things the way accountants do, and give each concept its own type:
  - `Currency` is a *value object*: it validates its code when created, so an invalid currency
    can't exist anywhere in the ledger. In JSON, the journal and Hazelcast it's still a plain
    `"USD"`. Its `type()` is `FIAT` or `NON_FIAT`, taken from ISO 4217 data in the JDK: fiat money
    has a minor unit in ISO (USD, EUR, JPY); crypto-assets, tokens and ISO units that aren't
    money in circulation (BTC, USDC, gold `XAU`, `XDR`) are non-fiat.
  - `JournalEntry` answers the questions asked of an entry: `currencies()`, `accounts()`,
    `totalDebits(currency)`, `totalCredits(currency)` and `netChange(account, currency)`.
  - `Account.wouldBeOverdrawnBy(currency, netChange)` states the overdraft rule where the
    account's type and overdraft setting live.
  - `Account.apply` reads as "for each leg posted to this account, post its amount to that
    currency's balance". A private `WorkingBalances` copy knows how a balance is found, or
    opened at zero in sorted position (`balanceSlotFor`, `openZeroBalance`).
  - `LedgerProcessor.validate` reads as the rules of double-entry bookkeeping, in order:
    `everyLegIsComplete`, `debitsEqualCreditsInEveryCurrency`, `noAccountIsOverdrawn`.
- *Pattern:* *ubiquitous language* and *value objects*, from domain-driven design.
- *Cost:* the readable version builds a few small lists and `Optional`s per command, where the
  old one allocated nothing. That hasn't been measured (exercise 2).

### Patterns at a glance

| Pattern | Where |
|---|---|
| Event sourcing, write-ahead log | `EventJournal`, `LedgerProcessor.commit` |
| Single writer, producer–consumer pipeline | `LedgerEngine`, `LedgerProcessor`, `ReplyHandler` |
| Object pool (pre-allocated slots) | `CommandSlot` |
| CQRS | writes via `LedgerEngine`, reads via `LedgerState` |
| Command | `LedgerCommand` |
| Strategy | `LedgerProperties.WaitStrategy` → Disruptor wait strategies |
| Execute-around / decorator | `LatencyTimer` |
| Dependency inversion | `Ticker`, `Clock`, constructor injection everywhere |
| Factory | `LedgerConfiguration`, `ClockConfig` (`@Bean` methods) |
| Value object | `Currency`, `Posting`, `JournalEntry`, `Account`, every `record` |
| Exception translation | `ApiExceptionHandler` |
| Architecture test (fitness function) | `ArchitectureTest` |

### Packages: purpose and why

```
com.offchain.ledger
├── model/        what the business is about
├── service/      what the business does
├── persistence/  where the data lives
├── web/          how the outside world talks to us
├── metrics/      how we measure it
├── logging/      how we report it to support
├── config/       how it's all assembled
└── client/       (future) how we call other systems
```

| Package | Purpose | Why it is separate |
|---|---|---|
| `model` | The vocabulary: `Account`, `Posting`, `LedgerCommand`, `LedgerEvent`, `CommandResult`. Immutable values plus pure rules (`Currency`, `JournalEntry`, `AccountType`). | It depends on **nothing** else in the project, so it's the easiest code to test and the safest to reuse. Business rules that need no I/O belong here. |
| `service` | Behaviour: the Disruptor engine, the single-writer processor, domain exceptions. | This is where decisions are made. Keeping it free of HTTP means it could equally be driven by a message queue or a CLI. |
| `persistence` | Storage: the Chronicle journal and its codec, Hazelcast state, and their health checks. | Isolates *how* data is stored. Replacing Hazelcast with another store would touch this package, not the business rules. |
| `web` | REST controllers, request and response shapes, error translation. | HTTP is a delivery detail. Controllers stay thin: validate input, call a service, shape the response. |
| `metrics` | Measurement: `Ticker` (durations), `LatencyTimer` (one-line timed calls), `LedgerMetrics` (every meter). | Every layer measures itself, so this sits at the bottom with `model` and depends on nothing else in the project. It lived in `service` at first, and that created two package cycles (see below). |
| `logging` | Support-facing logs: the `LogEvent` catalogue (stable codes with SOPs), `EventLog`, request ids and the ECS JSON encoder. | Like `metrics`, every layer reports through it, so it depends on nothing else in the project. Codes are a contract with support staff and alert rules, so they live in one place. |
| `config` | Settings (`LedgerProperties`) and the beans for infrastructure (`ChronicleQueue`, `HazelcastInstance`, `Clock`, `Ticker`). | Assembly is kept apart from logic, so logic never constructs its own infrastructure and tests can replace any of it. |
| `client` | Not present yet. Calls to external systems go here, and each must use the outbound proxy. | One place to audit every network call that leaves the system. |

The actual dependencies between packages, taken from the imports:

```mermaid
flowchart TD
    web --> service
    web --> persistence
    web --> model
    service --> config
    service --> persistence
    service --> model
    service --> metrics
    service --> logging
    web --> logging
    config --> persistence
    config --> metrics
    config --> logging
    persistence --> model
    persistence --> metrics
```

Every arrow points down: `model`, `metrics` and `logging` depend on nothing else in the project,
and nothing depends on `web`.

**A lesson from this codebase: how two cycles were removed.** At first, `Ticker`, `LatencyTimer`
and `LedgerMetrics` lived in `service`. That created two cycles:

- `service ↔ persistence`: `service` uses `persistence` to journal and apply events, and
  `persistence` used `service` for `LedgerMetrics`.
- `service ↔ config`: `service` uses `config` for `LedgerProperties`, and `config` used `service`
  for `Ticker`.

The cause was one misplaced responsibility: low-level measurement code lived in a high-level
package. The fix was to move it into its own `metrics` package that both sides depend on, turning
the cycles into a tree. No behaviour changed; only package names and imports did.

To keep it that way, `ArchitectureTest` (ArchUnit) checks the structure on every build. It fails
on a package cycle, on `model` or `metrics` depending on another project package, on HTTP types
outside `web`, and on anything depending on `web`. A test that guards a design property like this
is sometimes called a *fitness function*. When it fails, fix the design, not the rule.

`web` reading `persistence` directly is **deliberate**: it's the read side of CQRS. Queries
don't need to pass through the single writer.

### Why small methods help the JIT

Java code starts out **interpreted**. The JVM profiles which methods are hot, then compiles them
to machine code, first quickly (C1), then with heavy optimisation (C2). The single most important
C2 optimisation is **inlining**: copying a called method's body into the caller, so the call
disappears. Inlining matters less for the saved call itself than for what it **unlocks**:

- **Escape analysis and scalar replacement:** if an object never leaves the inlined code, the
  JVM can keep its fields in registers and never allocate it. This is how
  `metrics.stateRead().time(() -> map.get(key))` *can* cost zero allocations, but only if `time`
  and the lambda are inlined into the caller.
- **Constant folding and dead-code elimination:** values known at the call site flow into the
  inlined body, and branches that can't happen are removed.
- **Devirtualisation:** an interface call with one or two observed implementations becomes a
  direct call, and then can be inlined further.

Inlining is decided by **bytecode size**. These are the defaults on this project's JDK 25
(checked with `java -XX:+PrintFlagsFinal`):

| HotSpot setting | JDK 25 default | Meaning |
|---|---|---|
| `MaxInlineSize` | 35 bytes | Methods up to this size are inlined even when not hot |
| `FreqInlineSize` | 325 bytes | Hot methods up to this size are inlined |
| `InlineSmallCode` | 2500 bytes | An already-compiled method is inlined only if its machine code is smaller than this |
| `MaxInlineLevel` | 15 | Maximum depth of nested inlining |
| `DontCompileHugeMethods` | true | Methods over 8000 bytes of bytecode are **never** compiled; they stay interpreted |

What this means in this codebase (approximate sizes, from `javap -c`):

| Method | Bytecode | Consequence |
|---|---|---|
| `Ticker.elapsedSince` | ~9 B | Always inlinable |
| `Direction.signed` | ~14 B | Always inlinable |
| `JournalEntry.totalDebits` | ~9 B | Always inlinable |
| `LedgerProcessor.validate` | ~15 B | Always inlinable. It only chains the three rules below |
| `Account.signedBalance` | ~27 B | Always inlinable |
| `Account.wouldBeOverdrawnBy` | ~40 B | Inlined once hot |
| `LatencyTimer.time` | ~44 B | Inlined once hot. Until then, the lambda can't be scalar-replaced, which fits the benchmark result where one fork allocated and the other didn't |
| `LedgerProcessor.onEvent` | ~154 B | Inlined into the Disruptor loop once hot |
| `LedgerProcessor.noAccountIsOverdrawn` | ~143 B | The largest of the three rules; inlined once hot |

Before it was split into named rules, `validate` was one ~427 B method: **over 325, so it was
never inlined**, and its callers always paid a real call. Now every piece is under the limit.

So small methods are good for the JIT because they **fit under the inlining limits**, and
inlining is what enables the other optimisations. They're also good for people: a 10-line method
with a good name explains itself.

Caveats, so this isn't taken too far:
- Many tiny methods don't help if the call is **megamorphic** (more than two receiver types seen
  at one call site); those calls are usually not inlined at all.
- Deep chains of tiny methods can hit `MaxInlineLevel`.
- Never guess: measure with JMH (`./gradlew jmh`), and see the JIT's decisions with
  `-XX:+UnlockDiagnosticVMOptions -XX:+PrintInlining`.

### High cohesion, low coupling

These two words are often mixed up. The goal is **high** cohesion and **low** coupling:

- **Cohesion** is how closely the things *inside* one module belong together. **High is good.**
  `EventCodec` does exactly one thing (turn events into bytes and back). A class that encoded
  events, sent emails and computed interest would have **low** cohesion: every change to one
  concern risks breaking the others.
- **Coupling** is how much one module depends on *another*. **Low is good.** The fewer and
  narrower the connections, the more you can change, test and replace a module on its own.

How this project keeps coupling low:
- **Narrow interfaces:** services depend on `Ticker` (one method), not on the system clock.
- **Constructor injection:** a class lists its dependencies in one place, and tests replace them
  with fakes or mocks (`LedgerUnavailableTest` mocks the whole engine).
- **Events as the contract:** the processor and the state store communicate through immutable
  `LedgerEvent`s, not through each other's internals.
- **Edges translate:** HTTP lives only in `web`; Chronicle bytes only in `persistence`.

Where it was higher than ideal, and how that was fixed:
- **Was:** the package cycles described above, fixed by moving measurement into `metrics` and
  guarded by `ArchitectureTest`.
- **Was:** `LedgerProcessor.validate` did several jobs in one method (field checks, the balancing
  rule, overdraft checks). It's now one small method per rule, with the questions about an entry
  on `JournalEntry` and the overdraft rule on `Account` (decision 16).

### Exercises

1. **Add a layer rule:** add a `persistence → service` reference on purpose and run
   `./gradlew test`. The cycle rule fails, but its message only says "cycle detected". Add an
   explicit rule to `ArchitectureTest` (`persistence` must not depend on `service`), and compare
   the two failure messages. Which would help a teammate more? Then remove the reference.
2. **Measure readability's cost:** decision 16 made `validate` readable, at the price of a few
   small allocations per command. Write a JMH benchmark in `src/jmh` that validates a 4-leg FX
   entry against in-memory accounts, run it with `./gradlew jmh`, and read the time and
   `gc.alloc.rate.norm` (bytes per operation). Is it worth optimising? Measure before you decide.
3. **Add a snapshot:** store balances every N events, so recovery replays only the tail of the
   journal. Which decisions above does that touch?

## Deployment notes

* **Run only one writer.** Each node has its own processor and journal. Hazelcast shares state
  across nodes, but more than one active writer would create conflicting sequences. Run
  active/passive. For failover, put the journal on replicated storage (or use Chronicle Queue
  Enterprise replication) so the standby can take over from the same journal.
* The journal is memory-mapped, and the OS flushes it to disk asynchronously. A process crash
  loses nothing; losing power can lose the last writes that hadn't been flushed yet.

## Graceful shutdown

On `SIGTERM` (or `SIGINT`, Ctrl-C) the service stops in order, using Micronaut's shutdown hook and
graceful shutdown support, so no accepted work is lost and every resource is closed:

| # | Step | Done by | Limit |
|---|---|---|---|
| 1 | Stop accepting connections; let in-flight HTTP requests finish | Micronaut (`micronaut.lifecycle.graceful-shutdown`) | `LEDGER_SHUTDOWN_GRACE_PERIOD`, 15 s |
| 2 | Drain the ring buffer: commands still queued (say, from requests that timed out) are journaled and applied | `LedgerEngine`'s `@PreDestroy` | `LEDGER_DRAIN_TIMEOUT`, 10 s |
| 3 | Stop the Hazelcast member, handing partitions to other members, and close the Chronicle journal | Micronaut, destroying beans in dependency order | `LEDGER_HAZELCAST_SHUTDOWN_TIMEOUT`, 10 s |

* **Give the process longer than the limits add up to.** That's 35 s by default, so set the
  orchestrator's kill timeout to at least 45 s. Kubernetes' default `terminationGracePeriodSeconds`
  of 30 is too short for the worst case, and `SIGKILL` skips all of this. Most stops take far less
  than the limits.
* **Past a limit,** the service moves on to the next step. Requests still running after the grace
  period are cut off. Commands still queued after the drain are abandoned (`LEDGER-1006`); callers
  can resubmit them with the same `txId`. A clean stop logs `LEDGER-1007`.
* **Even a hard kill loses nothing that was journaled,** because state is replayed from the journal
  on startup. Graceful shutdown is about answering callers and closing cleanly.
* **Hazelcast's own JVM shutdown hook is off** (`hazelcast.shutdownhook.enabled=false`). It would run
  alongside Micronaut's hook and kill the member while commands are still draining. As a result a
  `SIGTERM` *during startup*, before Micronaut's hook is registered, just exits the JVM.
* **Send the signal to the Java process.** The container's entrypoint should `exec java …`, so that
  a shell doesn't swallow it.

## Contributing

### Commit messages (semantic-release)

Versions and release notes are generated by semantic-release from the commits on `main`, so
commits follow [Conventional Commits](https://www.conventionalcommits.org/). Every push to `main`
(the squash of a release PR) runs `.github/workflows/release.yml`: it runs the tests, then
semantic-release creates the `vX.Y.Z` tag and a GitHub release with notes. Nothing is released
if the tests fail, or if no commit since the last tag calls for a release.

```
<type>(<scope>)!: <subject>

<body: why, wrapped at 100>

Co-Authored-By: Name <email>
BREAKING-CHANGE: <what breaks and how to migrate>
```

| Type | Release |
|---|---|
| `feat` | minor |
| `fix`, `perf`, `refactor`, `revert` | patch |
| `docs`, `test`, `build`, `ci`, `chore`, `style` | none |
| `!` or a `BREAKING CHANGE:` footer | **major** |

Scopes: `api`, `engine`, `journal`, `state`, `model`, `config`, `metrics`, `logging`, `deps`. The subject is
imperative, starts with a lower-case letter, and has no full stop. Spell the breaking-change footer
`BREAKING-CHANGE:` or `BREAKING CHANGE:`, or semantic-release ignores it, and make it the **last**
line of the message: everything after it lands in the release notes. With trailers, use the
hyphenated form as the last trailer, so GitHub still sees the trailers. Write `#N` only for a real
reference; any `#4` becomes "closes #4" in the notes. `.githooks/commit-msg` (installed with
`scripts/dev.sh hooks`) rejects non-compliant messages before they're committed, and the
`commitlint` workflow checks every pull request's commits and title.

### Branching and merging

- Work branches come from `develop` and merge into it with a **merge commit**, never a squash or
  rebase.
- `develop` → `main` is a **squash** merge. The PR title becomes the release commit, so it must
  be a valid Conventional Commit carrying the highest bump in the branch.
- After every merge to `main`, **back-merge `main` into `develop`** with a merge commit, so the
  next release PR has no conflicts.
- **GitHub does not enforce these rules.** The repository is private on a free plan, where GitHub
  doesn't offer rulesets, so nothing blocks a direct push to `main` or `develop` or the wrong
  merge method. Follow them by hand, and only merge a pull request once its `commitlint` check
  has passed.
- `scripts/github-branch-rules.sh --apply` would enforce them with rulesets once the account has
  GitHub Pro (or the repository is public); run it without arguments for a dry run.
