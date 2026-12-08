package org.dempsay.pulse;

import java.util.List;

import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Append-only store port for {@link PresenceEvent}s.
 *
 * <p>Only append and read paths exist by design; there is no update or
 * delete (FR-6, FR-15 archiving is a later concern).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public interface PresenceEventStore {

    /**
     * Appends a presence event.
     *
     * @param event event to append
     * @return success wrapping the stored event, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<PresenceEvent> append(PresenceEvent event);

    /**
     * Returns all stored presence events in append order.
     *
     * @return success wrapping the events, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<List<PresenceEvent>> findAll();

    /**
     * Returns all stored events with the given id, in append order.
     *
     * @param id event id to look up
     * @return success wrapping the matching events (possibly empty), or a
     *         failure response
     * @since 1.0.0
     */
    ExceptionalResponse<List<PresenceEvent>> findById(String id);
}
