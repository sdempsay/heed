package org.dempsay.heed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.heed.api.StructuredRecord;
import org.dempsay.heed.core.port.CheckInEntryStore;
import org.dempsay.heed.core.port.StructuredRecordStore;
import org.dempsay.heed.store.HeedStoreFactory;
import org.dempsay.heed.store.HeedStoreGraph;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link ReparseSweep} against a stubbed Ollama and the
 * in-memory Aether stores (TODO item 10, PRD 5.2, FR-4, FR-6): a
 * successful re-parse appends a structured record referencing the
 * original, a still-failing entry stays raw for a later sweep, and the
 * append-only originals are never altered.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class ReparseSweepTest {

    private static final Instant T0 = Instant.parse("2026-12-08T09:00:00Z");
    private static final ZoneId ZONE = ZoneId.of("America/New_York");

    /** Timeout for stubs that answer or refuse promptly. */
    private static final Duration TIMELY_TIMEOUT = Duration.ofSeconds(1);

    private CheckInEntryStore entries;
    private StructuredRecordStore structured;
    private StubOllama ollama;

    /**
     * Builds the port adapters over fresh in-memory Aether stores.
     *
     * @since 1.0.0
     */
    @Before
    public void setUp() {
        final HeedStoreGraph stores = HeedStoreFactory.create(false, null);
        entries = stores.entries();
        structured = stores.structured();
    }

    /**
     * Stops the stub after each test.
     *
     * @since 1.0.0
     */
    @After
    public void tearDown() {
        if (Objects.nonNull(ollama)) {
            ollama.close();
        }
    }

    /**
     * A healthy model structures an unparsed entry: the sweep appends a
     * structured record referencing the original and leaves the
     * append-only original untouched (FR-4, FR-6).
     *
     * @since 1.0.0
     */
    @Test
    public void structuresUnparsedEntryWithoutAlteringOriginal() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.HEALTHY);
        final CheckInEntry raw = entry("entry-1", "30 minutes on ST-1", false);
        assertTrue(entries.append(raw).wasNoError());

        final ExceptionalResponse<Integer> swept = sweep().sweep();
        assertTrue(swept.wasNoError());
        assertEquals(1, swept.response().intValue());

        final List<StructuredRecord> records = structured.findAll().response();
        assertEquals(1, records.size());
        assertEquals("entry-1", records.get(0).entryId());
        assertEquals(StubOllama.PARSED_RECORD, records.get(0).structured());
        assertEquals(T0, records.get(0).parsedAt());

        // The original is never edited: still raw, parsed false.
        assertEquals(List.of(raw), entries.findAll().response());
    }

    /**
     * An entry already parsed is left alone: only parsed-false entries
     * are re-parsed, even when the model is healthy.
     *
     * @since 1.0.0
     */
    @Test
    public void skipsParsedEntry() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.HEALTHY);
        assertTrue(entries.append(entry("entry-1", "30 minutes on ST-1", true))
                .wasNoError());

        final ExceptionalResponse<Integer> swept = sweep().sweep();
        assertTrue(swept.wasNoError());
        assertEquals(0, swept.response().intValue());
        assertTrue(structured.findAll().response().isEmpty());
    }

    /**
     * A still-failing entry stays raw: a degraded model appends nothing
     * and the entry is never discarded (FR-4).
     *
     * @since 1.0.0
     */
    @Test
    public void leavesEntryRawWhenStillFailing() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.DEGRADED);
        final CheckInEntry raw = entry("entry-1", "30 minutes on ST-1", false);
        assertTrue(entries.append(raw).wasNoError());

        final ExceptionalResponse<Integer> swept = sweep().sweep();
        assertTrue(swept.wasNoError());
        assertEquals(0, swept.response().intValue());
        assertTrue(structured.findAll().response().isEmpty());
        assertEquals(List.of(raw), entries.findAll().response());
    }

    /**
     * A still-failing entry is retried on a later sweep: the first sweep
     * against a degraded model leaves it raw, and the next sweep against
     * a recovered model structures it (FR-4).
     *
     * @since 1.0.0
     */
    @Test
    public void retriesStillFailingEntryOnLaterSweep() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.DEGRADED);
        final CheckInEntry raw = entry("entry-1", "30 minutes on ST-1", false);
        assertTrue(entries.append(raw).wasNoError());
        assertEquals(0, sweep().sweep().response().intValue());

        ollama.close();
        ollama = StubOllama.start(StubOllama.Mode.HEALTHY);
        assertEquals(1, sweep().sweep().response().intValue());
        assertEquals(StubOllama.PARSED_RECORD,
                structured.findAll().response().get(0).structured());
        assertEquals(List.of(raw), entries.findAll().response());
    }

    /**
     * A second sweep is idempotent: an entry structured by the first
     * sweep is skipped even though the original stays parsed false, so
     * repeated sweeps never duplicate structured records.
     *
     * @since 1.0.0
     */
    @Test
    public void secondSweepSkipsAlreadyStructuredEntry() throws Exception {
        ollama = StubOllama.start(StubOllama.Mode.HEALTHY);
        assertTrue(entries.append(entry("entry-1", "30 minutes on ST-1", false))
                .wasNoError());

        assertEquals(1, sweep().sweep().response().intValue());
        assertEquals(0, sweep().sweep().response().intValue());
        assertEquals(1, structured.findAll().response().size());
    }

    private ReparseSweep sweep() {
        return new ReparseSweep(entries, structured,
                new OllamaClient(ollama.url(), "test-model", TIMELY_TIMEOUT),
                Clock.fixed(T0, ZoneOffset.UTC));
    }

    private static CheckInEntry entry(final String id, final String notes,
            final boolean parsed) {
        return new CheckInEntry(id, T0, ZONE, notes, T0.minusSeconds(1800), T0,
                List.of(), null, parsed);
    }
}
