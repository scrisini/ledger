# AGENTS.md

Guidance for AI coding agents (and humans) working in this repository. `README.md` is the
user-facing documentation: API, configuration, running locally. These rules apply to every change.

## Project

Double-entry, multi-currency ledger with an event-sourced journal.

- **Write path:** HTTP threads publish commands to an LMAX Disruptor ring buffer. One processor
  thread (the single writer) validates each command, appends the resulting event to a Chronicle
  Queue journal (write-ahead), then applies it to Hazelcast. A second stage completes the caller's
  future and records latency. No locks anywhere on this path.
- **State:** account balances live in Hazelcast `IMap`s and are derived purely from the journal.
  Every event has a gap-free `seq`; each account stores the last `seq` applied to it, so replaying
  any range of the journal is idempotent. On startup the journal is replayed into Hazelcast.
- **External systems:** none. Hazelcast members and the journal are internal; nothing goes through
  the outbound proxy today.
- **Surprising:** only **one** node may write at a time. Hazelcast shares state, but each node has
  its own journal and sequence, so two writers would conflict. Run active/passive.

- Java 25 (Gradle toolchain, downloaded by the Foojay resolver if missing). The Gradle daemon also
  runs on JDK 25 (`gradle/gradle-daemon-jvm.properties`), because the Micronaut Gradle plugin
  requires it.
- Micronaut 5.2.3 platform. Beans are declared with **Spring annotations** (`@Service`,
  `@Component`, `@Autowired`, `@Configuration`, `@Bean`), which micronaut-spring compiles into
  Micronaut bean definitions. No Spring container runs.
- Gradle wrapper with Kotlin DSL, Lombok, Micronaut Serialization (`@Serdeable`), Micrometer
- Chronicle Queue (journal), Hazelcast (state), LMAX Disruptor (single writer)

## Commands

```bash
./gradlew test                 # all tests (offline); must pass before committing
./gradlew compileJava          # fast compile check
./gradlew jmh                  # microbenchmarks in src/jmh (minutes; not part of test)
scripts/dev.sh check           # verify local prerequisites
scripts/dev.sh run [args...]   # the app on :8080; args are Micronaut --key=value properties
scripts/dev.sh status          # app and dependency health
scripts/dev.sh hooks           # install the commit-msg hook (once per clone)
scripts/test-commit-msg.sh     # test the hook after changing it or .commitlintrc.json
```

Never run `scripts/dev.sh reset` unless asked: it deletes local data. The journal in `data/journal`
is the ledger's source of truth; never delete it to "fix" state. Rebuild state from it instead with
`POST /api/v1/events/replay?reset=true`.

## Layout

```
com.offchain.ledger
├── config/       LedgerProperties (@ConfigurationProperties record), infrastructure beans, Clock
├── logging/      LogEvent catalogue, EventLog, RequestIds, ECS encoder: logs for support
├── metrics/      Ticker, LatencyTimer, LedgerMetrics: timing and meters, used by every layer
├── model/        immutable records: accounts, postings, commands, events, results
├── service/      LedgerEngine (Disruptor), LedgerProcessor (single writer), domain exceptions
├── persistence/  EventJournal + EventCodec (Chronicle), LedgerState (Hazelcast), health indicators
├── client/       all calls to external systems (none yet; each must honour the outbound proxy)
└── web/          REST controllers, ApiExceptionHandler (RFC 9457 problem details)
```

Dependencies point one way: `web → service → persistence → model, metrics`, with `config`
assembling the beans. `model`, `metrics` and `logging` depend on nothing else in the project, and nothing
depends on `web`. `ArchitectureTest` (ArchUnit) fails the build on a package cycle or a dependency
in the wrong direction; fix the design rather than the rule.

## Service standards

**Build and dependencies**
- Gradle wrapper with Kotlin DSL; the Java toolchain is the current LTS; the Foojay resolver is in
  `settings.gradle.kts`.
- The Micronaut platform's latest **stable** release (never milestones or RCs); let its BOM manage
  versions. Anything outside the BOM (Chronicle, Disruptor) gets an explicit version, checked
  against Maven Central first.
- Before relying on what a third-party library can do (proxy support, an API overload, a
  protocol), verify it in the library's source or bytecode rather than assuming. Work around a
  library bug with a small, documented subclass or patch plus a guard test that fails once
  upstream is fixed.

**REST API**
- Versioned resource paths: `/api/v1/...`.
- Errors are RFC 9457 problem details (`application/problem+json`) from `ApiExceptionHandler`:
  400 for invalid input (with a message saying what's wrong), 404 for unknown resources, 409 when
  a valid command conflicts with current state (duplicate account, insufficient funds), 503 when
  the ledger can't take the command (ring buffer full, timed out). Services throw domain
  exceptions; controllers don't build error responses. Framework errors (bad JSON, bean
  validation) use the same format via micronaut-problem-json.
- Validate input at the boundary, and never interpolate unvalidated input into queries or commands.
- Controllers that block (any Hazelcast or journal read) run on `@ExecuteOn(TaskExecutors.BLOCKING)`,
  which uses virtual threads; never block the Netty event loop.

**Logging** (for production support and log processors)
- Lombok `@Slf4j` on the class; never declare `LoggerFactory` loggers by hand.
- **Every operational log line is a catalogued event:** `LogEvent.X.at(log).with("tx_id", id).cause(e).log()`.
  Don't call `log.info/warn/error` directly. A new situation gets a new `LogEvent` constant, with
  a stable code (`LEDGER-nnnn`, never reused or renumbered), a fixed level and a summary saying
  what happened, what it means for callers and what happens next. It also gets a section in
  `docs/runbook.md` with the same anchor. `LogEventCatalogueTest` fails the build if either is
  missing.
- Levels: INFO for lifecycle and business outcomes, WARN for problems the system recovers from or
  that callers retry, ERROR for things a person must act on. Alert rules key on codes, so keep a
  code's level stable.
- Details are `ledger.*` fields (snake_case) holding identifiers and reasons (txId, seq, account
  id): never whole commands, request bodies, amounts in bulk, secrets or tokens.
- Field names follow the Elastic Common Schema (`event.code`, `event.reference`,
  `http.request.id`, `error.*`); constants are in `LogFields`.
- Production logs are ECS JSON, one object per line (`LEDGER_LOG_FORMAT=json`). Nothing else may
  write to stdout in that mode.
- Work handed to threads Micronaut doesn't manage must carry the request id:
  `try (RequestIds.Scope s = RequestIds.bind(requestId)) { ... }`.

**Configuration**
- Every setting is a field on the `LedgerProperties` record (or a nested record) under `ledger.*`,
  with a `@Bindable(defaultValue = ...)`, validated in the record's compact constructor so bad
  config fails fast at startup.
- Document each setting in `application.yml` (with a `LEDGER_…` environment placeholder where
  operators will set it) and in the README configuration table.
- Secrets come from environment variables only; never commit real credentials.

**Metrics and health**
- Micrometer. REST calls are timed by `http.server.requests` with p50/p95/p99 configured.
- Every call to a dependency (Chronicle, Hazelcast, any future external API) is wrapped in a
  `LatencyTimer`, which tags it `outcome=success|error`, plus counters for what it moves (events,
  postings). Write it as one line: `metrics.stateRead().time(() -> map.get(key))`; no
  hand-written start/stop or try/finally around a call.
- Meter names are `ledger.<area>.<thing>`; each meter keeps the same tag keys. Document meters in
  the README metrics table.
- A Micronaut `HealthIndicator` for each dependency (`hazelcast`, `journal`).

**Outbound network (security requirement)**
- Every connection to an external host goes through `ledger.outbound-proxy` when it is set, which
  is usually tinyproxy (HTTP `CONNECT`), or SOCKS5 where a client only supports that. Internal
  dependencies on the same network (Hazelcast members) are not proxied; say so in the README.
- **Fail closed:** if a client can't honour the proxy, refuse to start rather than connect
  directly; retries go through the proxy, never around it.
- Test each client against a fake proxy server in the test suite: it must reach the proxy, and
  fail when the proxy refuses.
- Document the destination hosts and ports the proxy must allow.

**Numbers**
- Money and quantities are never `double`, `float` or `BigDecimal` on the processing path. They
  are `long` minor units (fixed-point integers), and all arithmetic is overflow-checked with
  `Math.addExact`/`negateExact`, so overflow rejects the entry instead of wrapping.
- Balances are held in primitive `long[]` arrays; the processing path never boxes. `BigDecimal` is
  only allowed at system boundaries.
- Don't claim something is faster without measuring it. Measure with a JMH benchmark in
  `src/jmh` (`./gradlew jmh`; the gc profiler reports bytes allocated per operation).

**Time, concurrency and resilience**
- Inject `java.time.Clock` for wall-clock time and `Ticker` for durations; never call
  `Instant.now()`, `System.currentTimeMillis()` or `System.nanoTime()` directly. `Ticker.SYSTEM` is
  the one place `System.nanoTime()` is read, and tests substitute a hand-advanced ticker.
- Timeouts on all I/O: `ledger.command-timeout` bounds every request and
  `ledger.hazelcast.operation-timeout` every map operation. Virtual threads for blocking I/O.
- State is recovered from the journal before traffic starts (`LedgerEngine` is an eager `@Context`
  bean that replays in `@PostConstruct`).
- Shutdown belongs to Micronaut (README "Graceful shutdown"): graceful shutdown drains HTTP, then
  beans are destroyed dependents first, so `LedgerEngine` drains the ring buffer before the journal
  and Hazelcast close. Release a resource with `@PreDestroy` or `destroyMethod`, never a JVM
  shutdown hook: hooks run concurrently. `GracefulShutdownCapable` beans all run at once too,
  alongside the HTTP drain, so don't use it for anything HTTP requests still depend on. A new
  dependency's own shutdown hook must be turned off, as Hazelcast's is.
- All writes go through the single writer. Never mutate Hazelcast state from anywhere else.

**Tests**
- JUnit 5, AssertJ, Mockito. Tests run offline: no external network and no Docker. Hazelcast runs
  as an embedded member on a test port, and the journal goes in `build/test-journal/`.
- HTTP: `@MicronautTest` with the HTTP client; replace beans with `@MockBean`. Time: a fixed
  `Clock` via `@MockBean(Clock.class)`. Async: join the future, or use Awaitility; never
  `Thread.sleep` in assertions.
- Every behaviour change comes with tests. Code that integrates with real systems is also verified
  by running the app against them, and the result is reported honestly.

**Documentation and local development**
- `README.md` covers: what the service does, with a diagram; **Running locally** (prerequisites
  table, quick start, `scripts/dev.sh` commands, running without the script, troubleshooting);
  the REST API; configuration; metrics; data schema; layout; **Contributing** (commits, hook,
  branching).
- Dependencies for local development run from `docker-compose.yml` with health checks. There is
  none today: Hazelcast is embedded and the journal is a local directory.
- Shell scripts are bash 3.2 compatible (macOS) and also work under bash 5 (CI), and are
  shellcheck clean.

## Working agreements

- When a request is genuinely ambiguous (which library is meant, what a feature should do), ask.
  Otherwise choose a sensible default and say which one you chose.
- Verify before claiming: build, run the tests, run the app where it matters, and report failures
  as failures.
- One branch per change, cut from `develop` (from `main` if there's no `develop`). Never commit
  directly to `main` or `develop`.
- Commit, push, open pull requests, merge and delete branches only when asked to.
- Stage explicit paths. Never commit IDE files (`.idea/`, files the IDE staged) or edits you didn't
  make; mention them instead.
- Never `git commit --no-verify`. If the hook rejects a message, fix the message.
- Don't change repository settings, rulesets or remote branches unless asked. Scripts that do
  should default to a dry run.
- A developer may be running the app from their IDE. Check with
  `pgrep -fl com.offchain.ledger.Application`, start your own copy with a marker argument
  (`scripts/dev.sh run --ledger.instance=agent`), and stop only that one
  (`pkill -f 'ledger.instance=agent'`). Never kill processes by class name. Two copies share
  `data/journal` and the Hazelcast port unless you also pass `--ledger.journal.path=…` and
  `--ledger.hazelcast.port=…`.

## Commits and releases (semantic-release)

semantic-release picks the version and writes release notes from the commits on `main`, so every
commit follows [Conventional Commits](https://www.conventionalcommits.org/). The `release`
workflow runs it on every push to `main`, after the tests pass, and publishes the tag and GitHub
release. The rules are in
`.commitlintrc.json`, enforced by `.githooks/commit-msg` locally and by the `commitlint` workflow
on pull requests. `.releaserc.json` maps commit types to releases.

```
<type>(<scope>)!: <subject>          ← ≤ 100 characters (aim for ≤ 72)

<body: why, and anything non-obvious about how; wrapped at 100>

Refs: #123
Co-Authored-By: Name <email>
BREAKING-CHANGE: <what breaks and how to migrate>
```

| Type | Use for | Release |
|---|---|---|
| `feat` | new behaviour for API users or operators | minor |
| `fix` | a bug fix | patch |
| `perf` | faster or leaner, same behaviour | patch |
| `refactor` | restructuring with no behaviour change | patch |
| `revert` | undoing an earlier commit | patch |
| `docs`, `test`, `build`, `ci`, `chore`, `style` | everything else | none |
| any type with `!` or a `BREAKING CHANGE:` footer | incompatible change | **major** |

- **Scopes:** `api`, `engine`, `journal`, `state`, `model`, `config`, `metrics`, `logging`, `deps`. Lower-case
  kebab-case; other scopes only warn.
- **Subject:** an imperative verb, **starting with a lower-case letter** (`add REST endpoint`, not
  `REST endpoint…`), no full stop. Describe the effect for a changelog reader, not the
  implementation.
- **Breaking changes:** use `!` for any incompatible change to the API, configuration keys, the
  journal format or the Hazelcast data format, and describe it in a breaking-change footer. Spell
  it `BREAKING-CHANGE: ` or `BREAKING CHANGE: ` (upper case, colon, space); anything else is
  silently ignored by semantic-release, and the hook rejects it.
- **The breaking-change footer goes last.** semantic-release takes everything from the footer to
  the end of the message as the release note, so any line after it (`Co-Authored-By`, `Refs`)
  ends up in the published notes. When the message has trailers, write the hyphenated
  `BREAKING-CHANGE:` as the **last line of the trailer block**, directly after them with no blank
  line (indent continuation lines). The spaced `BREAKING CHANGE:` isn't a valid Git trailer, so
  putting it there would break the trailer block, and GitHub would drop the co-author credit.
  Tested with semantic-release 25.0.9: v1.0.0's notes picked up a `Co-Authored-By` line this way.
- **Write `#N` only for a real reference.** Any `#4` in a message becomes "closes #4" in the
  release notes, and the release bot comments on that issue or PR. To mention a pull request in
  passing, write "PR 4".
- Keep each commit to one logical change.

## Branching and merging

| Branch | Receives | Merge method |
|---|---|---|
| `main` | PRs from `develop` and hotfix branches | **squash**: one commit per PR |
| `develop` | PRs from work branches; back-merges from `main` | **merge commit**: never squash or rebase |
| `feat/…`, `fix/…`, `docs/…`, `ci/…` | your commits | branched from `develop` |

- **Work branch → `develop`: merge commit.** Squashing or rebasing would give the commits new ids
  and make every branch cut from `develop` conflict. Bring the branch up to date with
  `git merge origin/develop` first, and resolve conflicts on the branch.
- **`develop` → `main`: squash.** The **PR title becomes the one commit semantic-release reads**.
  It must be a valid Conventional Commit carrying the **highest** bump in the branch (`feat` if
  any feature, `!` if anything is breaking). The body keeps the commit messages, so
  breaking-change footers still count. Set the squash body to the messages of the commits that
  are **new** in this release. GitHub also lists commits already released by an earlier squash,
  and their footers and `#N` references would land in the notes a second time.
- **Back-merge `main` into `develop` after every squash** (PR, merge commit,
  `chore: back-merge main into develop`). Otherwise the next release PR replays old work and
  conflicts.
- **Hotfix:** branch from `main`, squash into `main`, then back-merge into `develop`.
- **None of this is enforced by GitHub** (see "Branch rules are not enforced" below): you are the
  enforcement. Before any push or merge, check the target branch and the merge method yourself.

## Project notes

- **semantic-release versions are pinned as a pair** in `.github/workflows/release.yml`. The
  `conventional-changelog-conventionalcommits` major must match the `conventional-changelog-writer`
  that semantic-release bundles (semantic-release 25 ships writer 8, so the preset is 9.x; preset
  10.x fails in `generateNotes`). Before changing either, dry-run against the real repository:
  `npx semantic-release --dry-run --no-ci` on a fresh clone of `main` with `GITHUB_TOKEN` set. It
  computes the next version and the notes without tagging or publishing.

- **Branch rules are not enforced.** The repository is private on a free GitHub plan, and GitHub
  only offers rulesets (and classic branch protection) on private repositories with Pro or Team,
  so `scripts/github-branch-rules.sh --apply` fails with HTTP 403 when it creates the rulesets.
  The owner chose to keep the repository private (2026-10-22). What is in place:
  - Repository merge settings: squash and merge commits allowed, rebase merging off, squash
    commits titled with the PR title and carrying the commit messages in the body.
  - `develop` exists, created from `main`.
  - The `commitlint` workflow runs on every pull request, but **nothing requires it to pass**.

  So GitHub won't stop a direct push to `main` or `develop`, a squash into `develop`, or a merge
  commit into `main`. Follow "Branching and merging" by hand, and don't merge a pull request
  until its `commitlint` check has passed. If the account moves to GitHub Pro (or the repository
  becomes public), run `scripts/github-branch-rules.sh --apply --create-develop` again; it updates
  the settings, creates the rulesets and skips `develop`, which already exists.

- **Event format is a contract.** `EventCodec` writes a versioned binary format to the journal.
  Never change an existing layout; add a new version byte and keep reading the old one. Changing
  the `Account` class changes the Hazelcast format: after deploying, run
  `POST /api/v1/events/replay?reset=true` (a single node rebuilds it on restart anyway).
- **Chronicle and Hazelcast need JVM module flags** on JDK 17+ (`--add-opens`/`--add-exports`).
  They are in `chronicleJvmArgs` in `build.gradle.kts`, applied to `run` and `test`, and written to
  the jar manifest so `java -jar` works. A new JVM launch path needs them too. On JDK 24+ they also
  include `--enable-native-access` and `--sun-misc-unsafe-memory-access=allow`: jffi and Chronicle
  rely on `sun.misc.Unsafe`, which the JDK is removing, so check their releases before each JDK
  upgrade.
- **logback-ecs-encoder 1.8.0 ignores SLF4J key-value pairs.** `EcsKeyValueEncoder` adds them
  through the encoder's `addCustomFields` hook. `EcsKeyValueEncoderTest` parses real output as
  JSON and fails if an upgrade breaks it; delete the subclass if a later version supports
  key-value pairs.
- **Don't return a zalando `Problem` as a response body.** micronaut-problem-json's `Problem` is a
  `Throwable`, and serialising it as a body leaks the stack trace. `ApiExceptionHandler` builds the
  RFC 9457 body as a plain map; `LedgerApiTest` guards against `stackTrace` reappearing.
- **Rejections are journaled too** (`CommandRejected` events, for audit) and consume a `seq`.
- **Replay counts:** `CommandRejected` events always count as "skipped" in a replay result, since
  they change no state.
- **Amounts have no configured scale.** They are minor units whose meaning (cents, satoshis) the
  caller owns. If the ledger ever has to convert or display decimals, add a per-currency scale
  table to `LedgerProperties`, fixed at startup.
