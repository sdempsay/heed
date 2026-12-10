package org.dempsay.heed;

import java.util.ArrayList;
import java.util.List;

import org.dempsay.heed.api.SubTask;
import org.dempsay.heed.core.port.SubTaskCatalog;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * A seedable fake sub-task catalog for tests, mirroring the
 * {@link StubOllama} pattern: it stands in for the read-only Jira
 * client so the daily job and {@code /state} are exercised without
 * Jira ever being reachable (TODO item 19).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
final class FakeSubTaskCatalog implements SubTaskCatalog {

    private final List<SubTask> subTasks = new ArrayList<>();

    private boolean down;

    /**
     * Adds a sub-task to the catalog.
     *
     * @param subTask sub-task the catalog knows
     * @return this catalog, for chaining
     * @since 1.0.0
     */
    FakeSubTaskCatalog seed(final SubTask subTask) {
        subTasks.add(subTask);
        return this;
    }

    /**
     * Puts the catalog in failure mode: every read fails, as when Jira
     * is unreachable.
     *
     * @since 1.0.0
     */
    void fail() {
        down = true;
    }

    @Override
    public ExceptionalResponse<List<SubTask>> findAll() {
        if (down) {
            return ExceptionalResponse.failure();
        }
        return ExceptionalResponse.success(List.copyOf(subTasks));
    }
}
