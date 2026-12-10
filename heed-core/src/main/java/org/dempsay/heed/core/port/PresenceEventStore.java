package org.dempsay.heed.core.port;

import java.util.List;

import org.dempsay.heed.api.PresenceEvent;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Append-only store port for {@link PresenceEvent}s.
 *
 * <p>Append and read are the only paths by design; there is no update
 * path (FR-6). The single delete path, {@link #retire}, exists only
 * for FR-15 archiving: raw events aged past the retention window are
 * retired once they have been rolled into entries. Entries and mapping
 * records stay append-only in their own stores.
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

    /**
     * Retires a presence event from the store (FR-15 archiving).
     *
     * <p>The one delete path on this port: the archiving job retires
     * raw events aged past the configured retention window, once they
     * have been rolled into entries. The event is read before it is
     * removed, so retiring an unknown id is a failure.
     *
     * @param id event id to retire
     * @return success wrapping the retired event, or a failure response
     * @since 1.0.0
     */
    ExceptionalResponse<PresenceEvent> retire(String id);
}
