# PRD updates — Heed

Requirements learned during implementation that are not (yet) reflected in
PRD.md. Folded back into the PRD at the next revision.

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
