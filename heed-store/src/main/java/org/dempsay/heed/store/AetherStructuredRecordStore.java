package org.dempsay.heed.store;

import java.util.List;

import org.dempsay.aether.api.access.AetherPrincipal;
import org.dempsay.aether.api.store.AetherPersisted;
import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.heed.api.StructuredRecord;
import org.dempsay.heed.core.port.StructuredRecordStore;
import org.dempsay.utils.exceptional.api.ExceptionalListener;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Aether-backed implementation of {@link StructuredRecordStore}.
 *
 * <p>Delegates persistence to an injected {@link AetherResourceStore};
 * tests inject the in-memory implementation, production a durable one.
 * The entry id keys the record, so an entry is structured at most once.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class AetherStructuredRecordStore implements StructuredRecordStore {

    private static final ExceptionalListener IGNORE = error -> {
        // Ports expose no listener; failures travel as response values.
    };

    private static final AetherPrincipal PRINCIPAL = AetherPrincipal.service("heed");

    private final AetherResourceStore<StructuredRecord> store;

    /**
     * Creates a store backed by the given Aether resource store.
     *
     * @param store backing resource store
     * @since 1.0.0
     */
    public AetherStructuredRecordStore(final AetherResourceStore<StructuredRecord> store) {
        this.store = store;
    }

    @Override
    public ExceptionalResponse<StructuredRecord> append(final StructuredRecord record) {
        return store.create(IGNORE, PRINCIPAL, record, record.entryId())
                .then(AetherPersisted::resource);
    }

    @Override
    public ExceptionalResponse<List<StructuredRecord>> findAll() {
        return store.list(IGNORE, PRINCIPAL)
                .then(persisted -> persisted.stream()
                        .map(AetherPersisted::resource)
                        .toList());
    }
}
