package org.dempsay.heed.core.port;

import java.util.List;

import org.dempsay.heed.api.PromptReply;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Append-only store port for {@link PromptReply}s.
 *
 * <p>One-tap replies never replace or delete an earlier reply; a new tap
 * appends a new reply (FR-2).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public interface PromptReplyStore {

    /**
     * Appends a one-tap reply.
     *
     * @param reply reply to append
     * @return success wrapping the stored reply, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<PromptReply> append(PromptReply reply);

    /**
     * Returns all stored replies in append order.
     *
     * @return success wrapping the replies, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<List<PromptReply>> findAll();

    /**
     * Returns all replies with the given id, in append order.
     *
     * @param id reply id to look up
     * @return success wrapping the matching replies (possibly empty), or a
     *         failure response
     * @since 1.0.0
     */
    ExceptionalResponse<List<PromptReply>> findById(String id);
}
