package org.dempsay.heed.core.port;

import java.util.List;

import org.dempsay.heed.api.MappingRecord;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Append-only store port for {@link MappingRecord}s.
 *
 * <p>Mapping results are separate records referencing entry ids, never
 * edits; no update or delete path exists (FR-6).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public interface MappingRecordStore {

    /**
     * Appends a mapping record.
     *
     * @param record record to append
     * @return success wrapping the stored record, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<MappingRecord> append(MappingRecord record);

    /**
     * Returns all mapping records in append order.
     *
     * @return success wrapping the records, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<List<MappingRecord>> findAll();

    /**
     * Returns all mapping records for the given entry id, in append order.
     *
     * @param entryId entry id to look up
     * @return success wrapping the matching records (possibly empty), or a
     *         failure response
     * @since 1.0.0
     */
    ExceptionalResponse<List<MappingRecord>> findByEntryId(String entryId);
}
