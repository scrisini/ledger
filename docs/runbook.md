# offchain-ledger runbook

Standard operating procedures for every event the ledger logs with a code. Each log line for a
catalogued event carries:

| Field | Example | Meaning |
|---|---|---|
| `event.code` | `LEDGER-3001` | Stable id of the event: the section of this runbook to follow |
| `event.reference` | `docs/runbook.md#ledger-3001` | Link to that section |
| `http.request.id` | `3f9c…` | The request that caused it; also returned in the `X-Request-Id` header and as `requestId` in error responses |
| `ledger.*` | `ledger.tx_id`, `ledger.seq` | Details of the event |
| `error.type`, `error.message`, `error.stack_trace` | | The exception, for errors |

Production logs are JSON in the Elastic Common Schema (`LEDGER_LOG_FORMAT=json`). Log lines
without an `event.code` come from libraries (Micronaut, Hazelcast); treat ERROR ones as
[LEDGER-3004](#ledger-3004) and escalate.

## Finding the log lines

Start from what you were given: a request id from a caller's error response, a txId, or a code
from an alert.

| Tool | All lines for one request | All lines for one code |
|---|---|---|
| Kibana (KQL) | `http.request.id : "3f9c…"` | `event.code : "LEDGER-3001"` |
| Splunk (SPL) | `index=<ledger index> "http.request.id"="3f9c…"` | `index=<ledger index> "event.code"="LEDGER-3001"` |
| New Relic (NRQL) | ``SELECT * FROM Log WHERE `http.request.id` = '3f9c…'`` | ``SELECT * FROM Log WHERE `event.code` = 'LEDGER-3001'`` |
| Plain text logs | `grep 3f9c…` | `grep LEDGER-3001` |

For a payment, search `ledger.tx_id` (or `ledger.reference`) for its txId. To see what the ledger
recorded, read the journal: `GET /api/v1/events?fromSeq=<ledger.seq>&limit=1`.

Suggested alerts: any **ERROR**; `LEDGER-2003` or `LEDGER-2004` more than a few times a minute;
`LEDGER-1006` at all.

## When to escalate to developers

Send the developers, in one message: the `event.code`, the `http.request.id`, the time range, and
the full log lines for that request id (including `error.stack_trace`). For state problems, add
`GET /health` and `GET /api/v1/trial-balance`.

---

## Lifecycle (1xxx)

<a id="ledger-1001"></a>
### LEDGER-1001: Opened the event journal

- **Level:** INFO. Normal at startup.
- **Means:** the Chronicle Queue journal at `ledger.journal_path` is open.
- **Check:** the path is the expected volume. A wrong path means the ledger starts with an empty
  history.

<a id="ledger-1002"></a>
### LEDGER-1002: Started the Hazelcast member

- **Level:** INFO. Normal at startup.
- **Means:** the member holding ledger state is running. `ledger.members` is `standalone` or the
  peer list.
- **Check:** in a cluster, the member count in `GET /health` (`hazelcast.details.members`) matches
  the deployment.

<a id="ledger-1003"></a>
### LEDGER-1003: Replaying the journal into Hazelcast

- **Level:** INFO. Normal at startup.
- **Means:** recovery is running; commands are not accepted until [LEDGER-1004](#ledger-1004).
  `ledger.journal_seq` is the last event in the journal, `ledger.from_seq` where replay starts.
- **If startup seems stuck:** a long journal takes time to replay. Watch for LEDGER-1004. If none
  arrives after several minutes, escalate with the last log lines.

<a id="ledger-1004"></a>
### LEDGER-1004: Ledger state recovered

- **Level:** INFO. Normal at startup.
- **Means:** Hazelcast is up to date with the journal. `ledger.applied` events were applied and
  `ledger.skipped` were already present. Replay starts after the last applied event, so a restart
  with surviving Hazelcast state applies little or nothing; after Hazelcast was lost, it applies the
  whole journal.

<a id="ledger-1005"></a>
### LEDGER-1005: Ledger engine started

- **Level:** INFO. Normal at startup; the service now accepts commands.

<a id="ledger-1006"></a>
### LEDGER-1006: Commands abandoned at shutdown

- **Level:** WARN.
- **Means:** at shutdown, commands were still queued after the drain time
  (`ledger.drain_timeout_ms`) and were abandoned. Their callers got an error or no response.
- **Impact:** none on balances: an abandoned command was either fully journaled and applied, or
  not processed at all.
- **Do:** tell callers to resubmit with the **same txId**. A posted one returns `DUPLICATE` and is
  not posted twice.
- **Escalate if:** it happens on routine deployments; the drain time may be too short for the load.

<a id="ledger-1007"></a>
### LEDGER-1007: Ledger engine stopped

- **Level:** INFO.
- **Means:** during a shutdown, the ring buffer drained: every command that reached it was
  journaled, applied and answered. `ledger.last_seq` is the last journaled event. The journal and
  Hazelcast close next.
- **Impact:** none. This is what a clean stop looks like.
- **Do:** nothing. If the instance stopped without this line or LEDGER-1006, it did not shut down
  cleanly (killed, or out of time): check the orchestrator's kill timeout against
  [Graceful shutdown](../README.md#graceful-shutdown), then confirm the restart reached LEDGER-1004.
- **Escalate if:** the restart doesn't reach LEDGER-1004.

## Commands (2xxx)

<a id="ledger-2001"></a>
### LEDGER-2001: Command rejected by a ledger rule

- **Level:** INFO. A business outcome, not a fault.
- **Means:** the command broke a rule and posted nothing. It's journaled as `CommandRejected` at
  `ledger.seq`. `ledger.rejection` is `INVALID` (malformed, unbalanced, unknown account; HTTP 400)
  or `CONFLICT` (account exists, insufficient funds; HTTP 409). `ledger.reason` says which rule.
- **Do:** give the caller `ledger.reason`. Most are fixed by the caller: balance debits and
  credits, fund the account, use an existing account id.
- **Escalate if:** a correct-looking entry is rejected. Include the txId and the reason.

<a id="ledger-2002"></a>
### LEDGER-2002: Transaction already posted

- **Level:** INFO.
- **Means:** a command reused a txId (`ledger.tx_id`) that was posted at `ledger.seq`. The caller
  got the original result (HTTP 200, `DUPLICATE`) and nothing was posted again. This is the normal
  outcome of a retry.
- **Check if unexpected:** if the caller meant a *new* transaction, they reused a txId by mistake.
  It must be unique per transaction.

<a id="ledger-2003"></a>
### LEDGER-2003: Ledger at capacity

- **Level:** WARN.
- **Means:** the ring buffer (`ledger.ring_size` slots) was full, so the command was refused with
  HTTP 503 without being processed.
- **Impact:** that command did nothing; retrying is safe.
- **Do:** check `ledger_ringbuffer_remaining` and `ledger_command_latency_seconds` in metrics, and
  the request rate. Short bursts recover on their own; callers should retry with backoff.
- **Escalate if:** it persists. The single writer is too slow (look at `ledger_state_apply_seconds`
  and `ledger_journal_append_seconds`) or the load needs a larger `ledger.disruptor.ring-size`.

<a id="ledger-2004"></a>
### LEDGER-2004: Command timed out

- **Level:** WARN.
- **Means:** the command wasn't finished within `ledger.timeout_ms` (`ledger.command-timeout`). The
  caller got HTTP 503, but the command **may still have been applied**.
- **Do:** tell the caller to retry with the **same txId**: they get `DUPLICATE` if it was applied,
  or it's posted now. Never retry with a new txId.
- **Check:** `ledger_state_apply_seconds` and `ledger_journal_append_seconds` for slow Hazelcast or
  disk, and `GET /health`.
- **Escalate if:** it repeats.

## Journal and state (3xxx)

<a id="ledger-3001"></a>
### LEDGER-3001: Event journaled but not applied to Hazelcast

- **Level:** ERROR.
- **Means:** the event at `ledger.seq` is safely in the journal (the source of truth), but writing
  it to Hazelcast failed (`error.*`). Before the next command, the ledger repairs state from the
  journal ([LEDGER-3002](#ledger-3002)).
- **Impact:** balances read from Hazelcast may lag until the repair. No money is lost or
  double-posted.
- **Check:** `GET /health` (`hazelcast`), Hazelcast member logs, and the network between members.
- **Do:** if the next commands succeed, it repaired itself. If LEDGER-3001 repeats, Hazelcast is
  unhealthy: restore it, then rebuild state with
  `POST /api/v1/events/replay?reset=true` (see [LEDGER-3003](#ledger-3003)).
- **Escalate:** always, with the stack trace.

<a id="ledger-3002"></a>
### LEDGER-3002: Repairing state from the journal

- **Level:** WARN. Follows [LEDGER-3001](#ledger-3001).
- **Means:** re-applying the journal from `ledger.from_seq`. Already-applied events are skipped, so
  this is safe.
- **Check:** the next command succeeds. If it fails with LEDGER-3004, escalate.

<a id="ledger-3003"></a>
### LEDGER-3003: Hazelcast state wiped for a rebuild

- **Level:** WARN.
- **Means:** an operator called `POST /api/v1/events/replay?reset=true`. Hazelcast state was cleared
  and is being rebuilt from the journal; [LEDGER-3005](#ledger-3005) follows.
- **Impact:** until it completes, balance reads may be incomplete.
- **Check:** this was a planned operation. If not, find who called it (the request id).

<a id="ledger-3004"></a>
### LEDGER-3004: Unexpected failure while processing a command

- **Level:** ERROR.
- **Means:** something failed that the ledger has no rule for: `ledger.command`,
  `ledger.reference` (txId or account id) and `error.*` say what. The caller got HTTP 500.
- **Impact:** if it failed before the journal append, nothing was recorded. Check
  `GET /api/v1/events` for the reference: no event means not recorded, and the caller can retry
  with the same txId.
- **Check:** `error.type`. A disk or file error points at the journal volume (space, permissions).
  A Hazelcast error points at the cluster.
- **Escalate:** always, with the full log lines for the request id.

<a id="ledger-3005"></a>
### LEDGER-3005: Journal replay completed

- **Level:** INFO.
- **Means:** an operator replay finished: from `ledger.from_seq`, `ledger.applied` events applied and
  `ledger.skipped` already present.
- **Check:** `GET /api/v1/trial-balance` reports `balanced: true`.
