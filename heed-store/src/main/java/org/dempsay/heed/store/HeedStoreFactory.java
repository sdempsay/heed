package org.dempsay.heed.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.aether.store.fs.FileSystemAetherResourceStore;
import org.dempsay.aether.store.memory.InMemoryAetherResourceStore;
import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.heed.api.DailySummary;
import org.dempsay.heed.api.MappingRecord;
import org.dempsay.heed.api.PresenceEvent;
import org.dempsay.heed.api.PromptReply;
import org.dempsay.heed.api.StructuredRecord;
import org.dempsay.heed.api.UnmatchedPost;
import org.dempsay.heed.core.port.CheckInEntryStore;
import org.dempsay.heed.core.port.DailySummaryStore;
import org.dempsay.heed.core.port.MappingRecordStore;
import org.dempsay.heed.core.port.PresenceEventStore;
import org.dempsay.heed.core.port.PromptReplyStore;
import org.dempsay.heed.core.port.StructuredRecordStore;
import org.dempsay.heed.core.port.UnmatchedPostStore;

/**
 * Builds the store graph, choosing memory or filesystem adapters.
 *
 * <p>The launcher and the tests share this factory rather than each
 * wiring stores by hand. A second copy would be free to drift from the
 * first, and a drift there is silent: one path could persist while
 * another silently kept state in memory.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.1.0
 */
public final class HeedStoreFactory {
    private HeedStoreFactory() {
    }

    /**
     * Wires every store port against the requested backing.
     *
     * @param persistent when true, bind filesystem adapters under {@code dataDir};
     *                   when false, bind in-memory adapters and ignore {@code dataDir}
     * @param dataDir data directory for the filesystem adapters
     * @return the wired store graph
     */
    public static HeedStoreGraph create(final boolean persistent, final Path dataDir) {
        if (persistent) {
            createDirectories(dataDir);
        }
        final PresenceEventStore presenceEvents = persistent
                ? new AetherPresenceEventStore(
                        fs(dataDir, PresenceEvent.class, "presence-events"))
                : new AetherPresenceEventStore(new InMemoryAetherResourceStore<>());
        final CheckInEntryStore entries = persistent
                ? new AetherCheckInEntryStore(fs(dataDir, CheckInEntry.class, "entries"))
                : new AetherCheckInEntryStore(new InMemoryAetherResourceStore<>());
        final MappingRecordStore mappings = persistent
                ? new AetherMappingRecordStore(fs(dataDir, MappingRecord.class, "mappings"))
                : new AetherMappingRecordStore(new InMemoryAetherResourceStore<>());
        final PromptReplyStore replies = persistent
                ? new AetherPromptReplyStore(fs(dataDir, PromptReply.class, "replies"))
                : new AetherPromptReplyStore(new InMemoryAetherResourceStore<>());
        final DailySummaryStore summaries = persistent
                ? new AetherDailySummaryStore(fs(dataDir, DailySummary.class, "summaries"))
                : new AetherDailySummaryStore(new InMemoryAetherResourceStore<>());
        final StructuredRecordStore structured = persistent
                ? new AetherStructuredRecordStore(
                        fs(dataDir, StructuredRecord.class, "structured"))
                : new AetherStructuredRecordStore(new InMemoryAetherResourceStore<>());
        final UnmatchedPostStore unmatchedPosts = persistent
                ? new AetherUnmatchedPostStore(
                        fs(dataDir, UnmatchedPost.class, "unmatched-posts"))
                : new AetherUnmatchedPostStore(new InMemoryAetherResourceStore<>());
        return new HeedStoreGraph(presenceEvents, entries, mappings, replies,
                summaries, structured, unmatchedPosts);
    }

    private static <T> AetherResourceStore<T> fs(final Path dataDir,
            final Class<T> type, final String name) {
        return new FileSystemAetherResourceStore<>(dataDir.resolve(name), type);
    }

    private static void createDirectories(final Path dataDir) {
        try {
            Files.createDirectories(dataDir);
        } catch (final IOException e) {
            throw new UncheckedIOException("Unable to create data directory " + dataDir, e);
        }
    }
}
