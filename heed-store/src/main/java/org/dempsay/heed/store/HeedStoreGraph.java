package org.dempsay.heed.store;

import org.dempsay.heed.core.port.CheckInEntryStore;
import org.dempsay.heed.core.port.DailySummaryStore;
import org.dempsay.heed.core.port.MappingRecordStore;
import org.dempsay.heed.core.port.PresenceEventStore;
import org.dempsay.heed.core.port.PromptReplyStore;
import org.dempsay.heed.core.port.StructuredRecordStore;
import org.dempsay.heed.core.port.UnmatchedPostStore;

/**
 * The store ports wired to a concrete backing.
 *
 * <p>This is the composition root's result: the launcher and the tests
 * obtain their ports here, so the two cannot disagree about which store
 * backs a port.
 *
 * @param presenceEvents the presence event log
 * @param entries check-in entries
 * @param mappings sub-task mapping records
 * @param replies prompt replies
 * @param summaries daily summaries
 * @param structured structured records from re-parse sweeps
 * @param unmatchedPosts posts that matched no sub-task
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.1.0
 */
public record HeedStoreGraph(
        PresenceEventStore presenceEvents,
        CheckInEntryStore entries,
        MappingRecordStore mappings,
        PromptReplyStore replies,
        DailySummaryStore summaries,
        StructuredRecordStore structured,
        UnmatchedPostStore unmatchedPosts) {
}
