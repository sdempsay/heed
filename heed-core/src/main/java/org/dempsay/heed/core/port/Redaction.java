package org.dempsay.heed.core.port;

import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * The review/redact step the weekly rollup must pass before it
 * leaves the machine (FR-7, TODO item 12): entry notes can contain
 * anything, so the Markdown pitch artifact is only released once
 * this step approves it.
 *
 * <p>Tests run against a fake that can be failed; a failing
 * redaction blocks the artifact —
 * {@link WeeklyRollup#markdown(Redaction)} answers a failure
 * response and nothing is handed off.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public interface Redaction {

    /**
     * Reviews the rendered rollup and returns the releasable
     * artifact.
     *
     * @param markdown the rendered Markdown rollup to review
     * @return success wrapping the artifact to release, or a failure
     *     response when the review does not pass
     * @since 1.0.0
     */
    ExceptionalResponse<String> redact(String markdown);
}
