package org.dempsay.pulse;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Minimal in-memory adapter for the heed store ports, used by unit tests
 * in place of {@code aether-store-memory} (FR-10).
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class InMemoryHeedStores {

    private InMemoryHeedStores() {
    }

    /**
     * In-memory {@link PresenceEventStore}.
     *
     * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
     * @since 1.0.0
     */
    public static final class PresenceEvents implements PresenceEventStore {
        private final List<PresenceEvent> events = new ArrayList<>();

        @Override
        public ExceptionalResponse<PresenceEvent> append(final PresenceEvent event) {
            Objects.requireNonNull(event, "event");
            synchronized (events) {
                events.add(event);
            }
            return ExceptionalResponse.success(event);
        }

        @Override
        public ExceptionalResponse<List<PresenceEvent>> findAll() {
            synchronized (events) {
                return ExceptionalResponse.success(List.copyOf(events));
            }
        }
    }

    /**
     * In-memory {@link CheckInEntryStore}.
     *
     * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
     * @since 1.0.0
     */
    public static final class Entries implements CheckInEntryStore {
        private final List<CheckInEntry> entries = new ArrayList<>();

        @Override
        public ExceptionalResponse<CheckInEntry> append(final CheckInEntry entry) {
            Objects.requireNonNull(entry, "entry");
            synchronized (entries) {
                entries.add(entry);
            }
            return ExceptionalResponse.success(entry);
        }

        @Override
        public ExceptionalResponse<List<CheckInEntry>> findAll() {
            synchronized (entries) {
                return ExceptionalResponse.success(List.copyOf(entries));
            }
        }

        @Override
        public ExceptionalResponse<List<CheckInEntry>> findById(final String id) {
            synchronized (entries) {
                return ExceptionalResponse.success(
                        entries.stream().filter(entry -> entry.id().equals(id)).toList());
            }
        }
    }

    /**
     * In-memory {@link MappingRecordStore}.
     *
     * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
     * @since 1.0.0
     */
    public static final class Mappings implements MappingRecordStore {
        private final List<MappingRecord> records = new ArrayList<>();

        @Override
        public ExceptionalResponse<MappingRecord> append(final MappingRecord record) {
            Objects.requireNonNull(record, "record");
            synchronized (records) {
                records.add(record);
            }
            return ExceptionalResponse.success(record);
        }

        @Override
        public ExceptionalResponse<List<MappingRecord>> findAll() {
            synchronized (records) {
                return ExceptionalResponse.success(List.copyOf(records));
            }
        }

        @Override
        public ExceptionalResponse<List<MappingRecord>> findByEntryId(final String entryId) {
            synchronized (records) {
                return ExceptionalResponse.success(
                        records.stream().filter(record -> record.entryId().equals(entryId)).toList());
            }
        }
    }
}
