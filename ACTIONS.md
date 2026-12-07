# ACTIONS — heed

Running log of work done in this repo. Read this first to establish history;
see TODO.md for what needs doing next.

## 2026-12-07 — TODO item 3: domain model and store ports

- Finished the item-3 implementation (files were already drafted; this pass
  reviewed them for correctness/style and closed the item).
- Models (immutable records, compact-constructor validation):
  - `PresenceEvent` (agent-generated id, type, UTC instant, zone) +
    `PresenceEventType` enum (ACTIVE/IDLE/LOCKED/WOKE) — FR-12 dedup id.
  - `CheckInEntry` (id, timestamp, zone, notes, presence window,
    `List<SubTaskSplit>` splits defensively copied, nullable `correctsId`
    for corrections) — FR-3/FR-6/FR-14.
  - `SubTaskSplit` (subTaskId + `Duration` minutes, rejects negative).
  - `MappingRecord` (id, entryId, snapshotted subTaskId/subTaskTitle,
    mappedAt) — separate append-only records, never entry edits.
- Store ports `PresenceEventStore`, `CheckInEntryStore`,
  `MappingRecordStore`: append + read (`findAll`, plus `findById` /
  `findByEntryId`) only — no update/delete path exists by design (FR-6).
- Tests: `InMemoryHeedStores` (in-memory adapters for the ports) and
  `HeedStoreTest` — 5 tests covering append/find order, multiple splits,
  correction-append referencing the original, mapping snapshot fields,
  negative-minutes rejection (FR-6, FR-10, FR-14).
- Style fix applied: `assertEquals(null, ...)` → `assertNull` in
  `HeedStoreTest.correctionAppendsNewEntryReferencingOriginal`.
- `mvn -q verify`: green. Checked off TODO item 3; committed source,
  TODO.md, and this log (target/ noise left alone per Housekeeping).

## 2026-12-07 — TODO item 2: service skeleton, config, and LAN bind

- Explored the baseline: empty src tree, PRD.md v0.2, TODO.md, pom.xml
  (exceptional 1.1.0-SNAPSHOT + jackson-databind), parent maven-parent
  1.1.0-SNAPSHOT.
- Read the java-guidance / maven-guidance skill files, the parent POM build
  rules (checkstyle at `validate` with `~/.m2/21/dempsay.org.xml`, warnings
  fail the build; `junit-support` profile gated on
  `src/test/resources/.junit`; jacoco min coverage is 0.0), and the
  Exceptional API surface (javap on the installed jar).
- Verified empirically: the JDK `HttpServer` dispatcher thread is
  non-daemon — the JVM stays alive after `main` returns once a server is
  started. Matters for the later entry-point item (needs a latch or
  equivalent).
- Created `src/test/resources/.junit` marker to activate the parent's
  JUnit 4 profile — no pom change, no new dependencies.
- Added `org.dempsay.pulse.WorkingHours`: record (days/start/end/zone,
  defensive `Set.copyOf`) with `defaults()` = Mon–Fri 08:00–17:00
  `America/Chicago` (FR-8).
- Added `org.dempsay.pulse.HeedConfig`: record (bindAddress, port,
  workingHours, ollamaUrl, apiKey, idleThreshold). Canonical constructor
  rejects wildcard bind addresses (`isAnyLocalAddress()`) so the listener
  is never 0.0.0.0, and null-checks the reference components. Constants
  `DEFAULT_OLLAMA_URL` (PRD §5.2) and `DEFAULT_IDLE_THRESHOLD` (FR-1,
  15 min). Bind address and API key have no defaults by design.
- Added `org.dempsay.pulse.HttpAdapter`: thin adapter over
  `com.sun.net.httpserver.HttpServer`, mirroring the agent-hub
  `HttpAdapter` pattern but thinner (no routing yet — later items).
  `start(config)` via `ExceptionalSupplier` (no try/catch), `address()`
  for the bound address, `close()` via `stop(0)`; `AutoCloseable`.
- Added `HttpAdapterTest`: starts on the configured address (loopback,
  asserted not wildcard), clean stop proven by rebinding the same
  address after `close()`; wildcard bind address rejected with
  `IllegalArgumentException`.
- `mvn -q verify`: green — 2 tests, 0 failures.
- Ran the §7a checkpoint review. Note: `code-review repo` exits 1
  silently in the installed jar version (fails after Ingest regardless of
  rulesDir); `code-review diff` works and was used. Verdict:
  APPROVE_WITH_NITS, health 9/10, no correctness/exception/javadoc
  findings.
  - Fixed: import ordering in `HttpAdapter.java` and `HttpAdapterTest.java`
    (rules §3: `java.*` first, then third-party, then project-internal).
  - Rejected with grounds: "record components not declared final" — Java
    forbids modifiers on record components (verified with javac:
    "record components cannot have modifiers"); record fields are
    implicitly final. "Test locals not final" — incorrect; all test
    locals are already `final`.
- Re-ran `mvn -q verify` after the fixes: green.
- Checked off TODO item 2; added a Housekeeping item for the tracked
  `target/` artifacts (41 files, seen by the review's general agent).
- Committed source, TODO.md, and this log (target/ noise left alone).
