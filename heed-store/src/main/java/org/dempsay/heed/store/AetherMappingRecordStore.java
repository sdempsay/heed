package org.dempsay.heed.store;

import java.util.List;

import org.dempsay.aether.api.access.AetherPrincipal;
import org.dempsay.aether.api.store.AetherPersisted;
import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.heed.api.MappingRecord;
import org.dempsay.heed.core.port.MappingRecordStore;
import org.dempsay.utils.exceptional.api.ExceptionalListener;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Aether-backed implementation of {@link MappingRecordStore}.
 *
 * <p>Delegates persistence to an injected {@link AetherResourceStore};
 * tests inject the in-memory implementation, production a durable one.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class AetherMappingRecordStore implements MappingRecordStore {

    private static final ExceptionalListener IGNORE = error -> {
        // Ports expose no listener; failures travel as response values.
    };

    private static final AetherPrincipal PRINCIPAL = AetherPrincipal.service("heed");

    private final AetherResourceStore<MappingRecord> store;

    /**
     * Creates a store backed by the given Aether resource store.
     *
     * @param store backing resource store
     * @since 1.0.0
     */
    public AetherMappingRecordStore(final AetherResourceStore<MappingRecord> store) {
        this.store = store;
    }

    @Override
    public ExceptionalResponse<MappingRecord> append(final MappingRecord record) {
        return store.create(IGNORE, PRINCIPAL, record, record.id())
                .then(AetherPersisted::resource);
    }

    @Override
    public ExceptionalResponse<List<MappingRecord>> findAll() {
        return store.list(IGNORE, PRINCIPAL)
                .then(persisted -> persisted.stream()
                        .map(AetherPersisted::resource)
                        .toList());
    }

    @Override
    public ExceptionalResponse<List<MappingRecord>> findByEntryId(final String entryId) {
        return store.list(IGNORE, PRINCIPAL)
                .then(persisted -> persisted.stream()
                        .map(AetherPersisted::resource)
                        .filter(record -> record.entryId().equals(entryId))
                        .toList());
    }
}
