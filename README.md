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
carry the `reference` and the `seq` of the journaled `CommandRejected` event:

```json
{"type": "about:blank", "title": "Conflict", "status": 409,
 "detail": "insufficient USD balance on alice", "instance": "/api/v1/transfers",
 "reference": "tx-42", "seq": 17}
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
| `ledger.hazelcast.cluster-name` | `LEDGER_HAZELCAST_CLUSTER_NAME` | `offchain-ledger` |
| `ledger.hazelcast.port` | `LEDGER_HAZELCAST_PORT` | `5701` |
| `ledger.hazelcast.members` | `LEDGER_HAZELCAST_MEMBERS` | empty = standalone; else comma-separated `host[:port]` |
| `ledger.hazelcast.backup-count` | `LEDGER_HAZELCAST_BACKUP_COUNT` | `1` (0–6) |
| `ledger.hazelcast.operation-timeout` | `LEDGER_HAZELCAST_OPERATION_TIMEOUT` | `10s` |
| `ledger.outbound-proxy.type` | `LEDGER_PROXY_TYPE` | `HTTP` (or `SOCKS`) |
| `ledger.outbound-proxy.host` | `LEDGER_PROXY_HOST` | blank (connect directly) |
| `ledger.outbound-proxy.port` | `LEDGER_PROXY_PORT` | `8888` |
| `micronaut.server.port` | `SERVER_PORT` | `8080` |

### Outbound proxy

The ledger currently makes **no connections to external hosts**, so the proxy settings have no
effect yet. Hazelcast members are internal peers on the same network and are not proxied. Any
external client added later must go through `LEDGER_PROXY_HOST` when it is set (HTTP `CONNECT`,
e.g. tinyproxy, or SOCKS5), and fail closed: the service refuses to start rather than connect
directly. Destinations the proxy must allow:

| Destination | Port |
|---|---|
| none | — |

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

## Layout

```
com.offchain.ledger
├── config/       LedgerProperties, infrastructure beans (Chronicle, Hazelcast), Clock
├── model/        accounts, postings, commands, events, results
├── service/      LedgerEngine (Disruptor), LedgerProcessor (single writer), metrics, exceptions
├── persistence/  EventJournal + EventCodec, LedgerState, health indicators
└── web/          REST controllers, ApiExceptionHandler
```

## Deployment notes

* **Run only one writer.** Each node has its own processor and journal. Hazelcast shares state
  across nodes, but more than one active writer would create conflicting sequences. Run
  active/passive. For failover, put the journal on replicated storage (or use Chronicle Queue
  Enterprise replication) so the standby can take over from the same journal.
* The journal is memory-mapped, and the OS flushes it to disk asynchronously. A process crash
  loses nothing; losing power can lose the last writes that hadn't been flushed yet.

## Contributing

### Commit messages (semantic-release)

Versions and release notes are generated by semantic-release from the commits on `main`, so
commits follow [Conventional Commits](https://www.conventionalcommits.org/):

```
<type>(<scope>)!: <subject>

<body: why, wrapped at 100>

BREAKING CHANGE: <what breaks and how to migrate>
```

| Type | Release |
|---|---|
| `feat` | minor |
| `fix`, `perf`, `refactor`, `revert` | patch |
| `docs`, `test`, `build`, `ci`, `chore`, `style` | none |
| `!` or a `BREAKING CHANGE:` footer | **major** |

Scopes: `api`, `engine`, `journal`, `state`, `model`, `config`, `metrics`, `deps`. The subject is
imperative, starts with a lower-case letter, and has no full stop. Write `BREAKING CHANGE:` exactly
like that, or semantic-release ignores it. `.githooks/commit-msg` (installed with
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
