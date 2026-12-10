package org.dempsay.heed.core.port;

import java.util.List;

import org.dempsay.heed.api.DailySummary;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Append-only store port for {@link DailySummary} watermarks.
 *
 * <p>One watermark per summarized day; no update or delete path exists
 * by design (FR-6).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public interface DailySummaryStore {

    /**
     * Appends a daily-summary watermark.
     *
     * @param summary watermark to append
     * @return success wrapping the stored watermark, or a failure
     *     response
     * @since 1.0.0
     */
    ExceptionalResponse<DailySummary> append(DailySummary summary);

    /**
     * Returns all stored watermarks in append order.
     *
     * @return success wrapping the watermarks, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<List<DailySummary>> findAll();
}
