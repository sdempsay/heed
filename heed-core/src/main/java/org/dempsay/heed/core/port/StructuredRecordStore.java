package org.dempsay.heed.core.port;

import java.util.List;

import org.dempsay.heed.api.StructuredRecord;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Append-only store port for {@link StructuredRecord}s.
 *
 * <p>Re-parse results are separate records referencing entry ids; the
 * originals are never edited (FR-6). No update or delete path exists
 * by design.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public interface StructuredRecordStore {

    /**
     * Appends a structured record.
     *
     * @param record record to append
     * @return success wrapping the stored record, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<StructuredRecord> append(StructuredRecord record);

    /**
     * Returns all stored structured records in append order.
     *
     * @return success wrapping the records, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<List<StructuredRecord>> findAll();
}
