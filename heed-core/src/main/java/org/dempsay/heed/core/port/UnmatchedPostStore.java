package org.dempsay.heed.core.port;

import java.util.List;

import org.dempsay.heed.api.UnmatchedPost;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Append-only store port for {@link UnmatchedPost}s.
 *
 * <p>One post per day with unmatched work; no update or delete path
 * exists by design (FR-6).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public interface UnmatchedPostStore {

    /**
     * Appends a no-carrier post.
     *
     * @param post post to append
     * @return success wrapping the stored post, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<UnmatchedPost> append(UnmatchedPost post);

    /**
     * Returns all stored posts in append order.
     *
     * @return success wrapping the posts, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<List<UnmatchedPost>> findAll();
}
