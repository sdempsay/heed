package org.dempsay.heed.core.port;

import java.util.List;

import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Append-only store port for {@link CheckInEntry}s.
 *
 * <p>Corrections append a new entry referencing the original id; no
 * update or delete path exists (FR-6).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public interface CheckInEntryStore {

    /**
     * Appends a check-in entry.
     *
     * @param entry entry to append
     * @return success wrapping the stored entry, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<CheckInEntry> append(CheckInEntry entry);

    /**
     * Returns all stored entries in append order.
     *
     * @return success wrapping the entries, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<List<CheckInEntry>> findAll();

    /**
     * Returns all entries with the given id, in append order.
     *
     * @param id entry id to look up
     * @return success wrapping the matching entries (possibly empty), or a
     *         failure response
     * @since 1.0.0
     */
    ExceptionalResponse<List<CheckInEntry>> findById(String id);
}
