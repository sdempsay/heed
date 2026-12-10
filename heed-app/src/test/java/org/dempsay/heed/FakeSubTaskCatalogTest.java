package org.dempsay.heed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import org.dempsay.heed.api.SubTask;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Tests for {@link FakeSubTaskCatalog} (TODO item 19): the fake
 * answers with the seeded sub-tasks and fails every read once put in
 * failure mode, so the daily job and {@code /state} are exercised
 * without Jira ever being reachable.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public class FakeSubTaskCatalogTest {

    /**
     * The fake answers with the seeded sub-tasks, in seed order.
     *
     * @since 1.0.0
     */
    @Test
    public void answersWithSeededSubTasks() {
        final FakeSubTaskCatalog catalog = new FakeSubTaskCatalog()
                .seed(new SubTask("st-1", "Focus work"))
                .seed(new SubTask("st-2", "Deep work"));
        final ExceptionalResponse<List<SubTask>> found = catalog.findAll();
        assertTrue(found.wasNoError());
        assertEquals(2, found.response().size());
        assertEquals("st-1", found.response().get(0).id());
        assertEquals("Focus work", found.response().get(0).title());
        assertEquals("st-2", found.response().get(1).id());
        assertEquals("Deep work", found.response().get(1).title());
    }

    /**
     * Once in failure mode every read fails, as when Jira is
     * unreachable.
     *
     * @since 1.0.0
     */
    @Test
    public void failsEveryReadWhenDown() {
        final FakeSubTaskCatalog catalog = new FakeSubTaskCatalog()
                .seed(new SubTask("st-1", "Focus work"));
        catalog.fail();
        assertTrue(catalog.findAll().wasError());
        assertTrue(catalog.findAll().wasError());
    }
}
