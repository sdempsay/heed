package org.dempsay.heed.api;

import java.time.Instant;
import java.util.Objects;

/**
 * An append-only record mapping one entry to one SP sub-task.
 *
 * <p>Mapping results are separate records referencing entry ids, never
 * edits to entries (FR-6). The sub-task id and title are snapshotted at
 * mapping time so history does not drift (FR-7).
 *
 * @param id unique mapping record id
 * @param entryId id of the mapped check-in entry
 * @param subTaskId SP sub-task id snapshotted at mapping time
 * @param subTaskTitle SP sub-task title snapshotted at mapping time
 * @param mappedAt UTC instant the mapping was made
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public record MappingRecord(
        String id,
        String entryId,
        String subTaskId,
        String subTaskTitle,
        Instant mappedAt) {

    public MappingRecord {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(entryId, "entryId");
        Objects.requireNonNull(subTaskId, "subTaskId");
        Objects.requireNonNull(subTaskTitle, "subTaskTitle");
        Objects.requireNonNull(mappedAt, "mappedAt");
    }
}
