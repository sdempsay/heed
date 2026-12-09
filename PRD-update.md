# PRD updates — Heed

Requirements learned during implementation that are not (yet) reflected in
PRD.md. Folded back into the PRD at the next revision.

## 2026-12-09 — Housekeeping: ApiKeys shared-key/per-agent-key model

The PRD says "per-agent key if possible so it can be revoked per
device" but does not say what happens when a device also holds the
shared key. Documented per the 2026-12-07 Peyton review item:

- The shared key is always accepted, so revoking an agent key does
  not lock out a device that also holds the shared key. An agent that
  must be individually revocable is issued only a per-agent key, never
  the shared one (ApiKeys class Javadoc; README).
- `ApiKeys.isValid` compares the shared key and each agent key with
  `MessageDigest.isEqual` — constant time — instead of `String.equals`
  or `containsValue`, so response timing does not reveal how much of a
  wrong key was correct.
- The shared-key/per-agent-key model itself is unchanged: the shared
  key remains accepted on every endpoint.

## 2026-12-08 — TODO item 13: presence-event retention/archiving (FR-15)

FR-15 says raw presence events are retired "once they are rolled into
entries", per configuration. `CheckInEntry` carries no presence-event id
references (window bounds only; per-event rollout tracking is TODO item
18, not done), so the implementation picked the following
interpretations (assumptions stated for review):

- "Rolled into entries" is operationalized as a time-based retention
  window: an event strictly older than `now − retention` has had its
  chance to be consumed by the entry, summary, and rollup flows and is
  retired. The retention window is the configurable knob FR-15 asks
  for.
- `retire(String id)` is the one delete path on `PresenceEventStore`,
  and the one carve-out from append-only (FR-6): the archiving job only
  ever retires raw presence events. Entries and mapping records live in
  their own append-only stores and are never edited or retired, so they
  remain intact and queryable after a pass.
- Retention is a constructor parameter of the `PresenceEventArchiver`
  job (`Duration` plus a `Clock`), not a `HeedConfig` field: there is
  no composition root yet, and `HeedConfig` is consumed as-is by the
  existing tests. Fold it into config when a wiring point exists.
- A pass is idempotent (retired events are gone) and a per-event retire
  failure never aborts the pass — the failed event stays for the next
  pass, following the `ReparseSweep` precedent.
- No endpoint or scheduler trigger is wired: the AC requires the job
  and its test only, matching how the other jobs are exercised until a
  composition root exists.

## 2026-12-08 — TODO item 19: read-only Jira sub-task catalog (SubTaskCatalog port)

The PRD says the service maps check-ins to SP sub-tasks and carries the
open sub-tasks in `/state`, but leaves the sub-task source open. Shawn
decided (PRD §4 decision, commit d6ee330): a read-only Jira client
behind a `SubTaskCatalog` port, a fake for tests, credentials from
config or environment and never committed, no writes to Jira ever.
Implementation picked the following interpretations (assumptions
stated for review):

- The port is `SubTaskCatalog` with a single `findAll()` returning
  `ExceptionalResponse<List<SubTask>>`; `SubTask` is a top-level
  record (id, title), replacing `StateEndpoint.SubTaskWire` — the
  `/state` JSON field order (id, title) is unchanged.
- Credentials are environment-only: `JiraSubTaskCatalog.fromEnvironment()`
  reads `HEED_JIRA_BASE_URL`, `HEED_JIRA_USER`, and
  `HEED_JIRA_API_TOKEN` and fails fast when any is unset. `HeedConfig`
  stays an 8-component record; an explicit-value constructor exists for
  wiring and tests. Nothing credential-shaped is committed.
- No new Maven dependency: the client uses the JDK
  `java.net.http.HttpClient` plus the existing jackson-databind,
  mirroring `OllamaClient`'s pattern. (Flagged per the AC: none added.)
- Search JQL (the PRD names no status values):
  `project = SP AND issuetype = "Sub-task" AND statusCategory != Done`,
  one page of results, fields `key,summary` — enough for a
  personal-scale project. Any non-200 response fails the read; a 5s
  default timeout keeps a slow Jira from delaying a pass or a poll.
- Failure semantics: a catalog read failure fails the whole daily pass
  with nothing written (no mapping, watermark, or post), retried on the
  next run; `/state` answers 500. The fake (`FakeSubTaskCatalog`,
  test-only, seedable with a fail mode) lets every test run without
  Jira being reachable.
- Known sub-tasks now come from the catalog, superseding the item-11
  interpretation that titles come from mapping history. Mapping history
  is still read for the retry-dedup keys (entryId, subTaskId). The
  housekeeping TODO about `StateEndpoint`'s stale-title divergence is
  superseded by this work.

## 2026-12-08 — TODO item 11: daily summarization and sub-task mapping (FR-11)

The PRD says a daily summarization job maps the previous day's hits to SP
sub-tasks and batches unmatched work into a no-carrier post, but leaves the
day boundary, the watermark, and the post's shape open. Implementation
picked the following interpretations (assumptions stated for review):

- Day boundary: the configured working-hours zone (default `America/Chicago`).
  "Today" is never summarized — it becomes owed on the next day's run. Owed
  days run from the day after the latest watermark (or, bootstrapping, the
  day of the oldest entry) through yesterday; with no entries at all the run
  is a no-op.
- The per-day watermark is an explicit append-only record — `DailySummary`
  (id, day, summarizedAt) behind `DailySummaryStore` — the only trace of a
  summarized day, including an empty one; a catch-up run reads the
  watermarks to know which days are still owed.
- "No-carrier post" is an append-only record — `UnmatchedPost`
  (id, day, entryIds, createdAt) behind `UnmatchedPostStore` — carrying just
  the entry ids, at most one per day with unmatched work. No carrier client
  exists, so no outbound call is made.
- Sub-task titles come from the mapping history itself (PRD 4 read-only
  mapping; no SP/Jira client or directory port yet): the snapshot title is
  the `subTaskTitle` of the record with the latest `mappedAt` for that
  sub-task id (store list order is by record id, not chronology). A split
  naming a sub-task id with no title anywhere in the history is unknown: the
  entry lands in the day's post, never mapped with a placeholder title.
- An entry whose splits name known sub-task ids gets a `MappingRecord` per
  split; an entry with no splits or any unknown split id lands in the day's
  post — an entry may appear in both the mapping and the post.
- Idempotency follows the `ReparseSweep` precedent: an already-mapped
  (entryId, subTaskId) pair is skipped, a failed day is left unwatermarked
  and retried without duplicating records, and a per-day post guard stops a
  retry from appending a second post.
- Trigger: `PresenceEventsEndpoint` runs the summarizer after a successful
  persist when the batch contains an ACTIVE event (the day's first active
  event); its result is discarded, so a summarization failure never breaks
  event ingestion — the endpoint answers 200 either way.
- `ReparseSweep` stays standalone: item 11 adds the daily job's trigger but
  no job loop exists, so the re-parse recovery trigger ("once Ollama is
  back") remains open.

## 2026-12-08 — TODO item 10: re-parse sweep mechanics (FR-4, FR-6)

The PRD says a re-parse sweep structures previously unparsed entries but
leaves the storage and trigger open. Implementation picked the following
interpretations (assumptions stated for review):

- Structured records live in a new append-only store: `StructuredRecord`
  (entryId, structured JSON text, parsedAt) behind `StructuredRecordStore`,
  keyed by the entry id so an entry is structured at most once. The
  append-only originals are never altered — the FR-6 pattern applied to
  re-parse results, answering item 9's open question.
- The sweep skips entries that already have a structured record, so
  repeated sweeps are idempotent even though the original keeps
  `parsed: false` forever. Entries stored `parsed: true` are not re-parsed:
  item 9 kept only the flag and discarded the parse result, and the sweep
  AC targets `parsed: false` entries only.
- A still-failing entry is never discarded: it stays raw and is retried on
  a later sweep. Per-entry parse/append failures never abort the sweep.
- Trigger: the PRD trigger is "once Ollama is back" and the `Scheduler` is
  pure computation by design, so item 10 lands `ReparseSweep` as a
  standalone component whose `sweep()` returns the count structured.
  Wiring the recovery trigger (health detection or the job loop) belongs
  to item 11+; no new HTTP endpoint is added and the PRD 5.3 contract is
  unchanged.

## 2026-12-08 — TODO item 9: Ollama phrasing and parsing semantics (FR-4, FR-5)

The PRD says replies are parsed into structured records and unparsed entries
are re-parsed later, but leaves the mechanics open. Implementation picked the
following interpretations (assumptions stated for review):

- FR-4's "replies" means check-in entries: the one-tap `PromptReply` carries
  no free text, so the Ollama parse target is the entry's `notes` raw text.
  A parse failure (down/slow/degraded/non-JSON reply) stores the raw text
  with `parsed: false`; the entry is never dropped.
- `parsed` is a service-side field on `CheckInEntry` (its 9th component),
  not a wire field: `EntryWire` stays at 8 fields and Jackson still rejects
  unknown wire fields with 400.
- Ordering: the clock-skew guard and id dedup run before the Ollama call, so
  a down or slow Ollama cannot change the 400/dedup semantics.
- Phrasing runs per `GET /state` poll when a prompt is due (60 s poll
  interval, bounded by the 3 s timeout); `phrasePrompt` always returns a
  prompt — canned on any failure — so a slow model never delays or
  suppresses a prompt.
- Item 9 persists no separate structured-record store: the re-parse sweep
  (item 10) must decide where structured records live without altering the
  append-only originals.
- `HeedConfig` is unchanged (only `ollamaUrl` is configurable); the model
  name and timeout are chosen when app assembly wires the production
  client.

## 2026-12-08 — TODO item 8: one-tap reply semantics (FR-2)

The PRD says the contract supports one-tap "snooze 15" and "in a meeting"
replies but does not define what each reply does. Implementation picked the
following interpretations (assumptions stated for review):

- **`snooze-15`** suppresses ALL prompts — including away-recovery — for 15
  minutes from the reply timestamp. A reply dated after the Studio clock is
  ignored until the clock reaches it.
- **`in-a-meeting`** holds scheduled check-in prompts (`ask`) until a
  check-in entry is posted at or after the reply timestamp. It does NOT
  suppress away-recovery: the recovery question is the highest-value prompt,
  so it still fires during a meeting hold.
- Replies are append-only records (`PromptReply`: id, kind, timestamp,
  zone) posted to `POST /replies` with the same auth, clock-skew guard, and
  id-dedup rules as the other ingest endpoints.

## 2026-12-09 — Check-in notes may be missing or empty (TODO item 65)

The Peyton review (2026-12-07) noted that `CheckInEntry` requires
notes non-null, so an entry with no notes gets a 400, and asked
whether empty/absent notes should be allowed — a one-tap "in a
meeting" reply (item 8) might carry none. Decided 2026-12-09: yes,
notes may be missing or empty.

- HTTP-CONTRACT.md already stipulated the behavior: `notes` is
  optional and "Missing notes are treated as an empty string"; the
  code lagged the contract, and this change brings the code in line.
- `CheckInEntriesEndpoint.validateEntry` normalizes a missing or null
  `notes` wire field to `""` at the boundary. `CheckInEntry`,
  `ValidatedEntry`, and the Ollama parse (`OllamaClient.parseReply`)
  keep their non-null invariants; empty notes flow through the parse
  unchanged, so no skip-parse logic was added.
- Test: `acceptsEntryWithoutNotes` covers notes omitted entirely and
  notes present but null; both store with `notes` `""`.
