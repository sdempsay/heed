package org.dempsay.heed.core.port;

import java.util.List;

import org.dempsay.heed.api.SubTask;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Read-only port over the SP sub-task source (TODO item 19, PRD 4).
 *
 * <p>The production implementation is a read-only Jira client
 * ({@link JiraSubTaskCatalog}) — no writes to Jira, ever — and tests
 * run against a fake, so the daily job and {@code /state} never
 * depend on Jira being reachable to know which sub-tasks exist.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public interface SubTaskCatalog {

    /**
     * Lists the known sub-tasks.
     *
     * @return success wrapping the known sub-tasks, or a failure
     *     response when the source is unreachable or errors
     * @since 1.0.0
     */
    ExceptionalResponse<List<SubTask>> findAll();
}
