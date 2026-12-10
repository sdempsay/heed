package org.dempsay.heed.api;

import java.util.Objects;

/**
 * One SP sub-task in the catalog: the sub-task id and its current
 * title (TODO item 19, PRD 4).
 *
 * @param id SP sub-task id
 * @param title SP sub-task title
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record SubTask(String id, String title) {

    public SubTask {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(title, "title");
    }
}
