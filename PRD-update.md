# PRD updates — Heed

Requirements learned during implementation that are not (yet) reflected in
PRD.md. Folded back into the PRD at the next revision.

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
