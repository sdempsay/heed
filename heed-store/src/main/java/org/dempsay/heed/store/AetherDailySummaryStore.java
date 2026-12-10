package org.dempsay.heed.store;

import java.util.List;

import org.dempsay.aether.api.access.AetherPrincipal;
import org.dempsay.aether.api.store.AetherPersisted;
import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.heed.api.DailySummary;
import org.dempsay.heed.core.port.DailySummaryStore;
import org.dempsay.utils.exceptional.api.ExceptionalListener;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Aether-backed implementation of {@link DailySummaryStore}.
 *
 * <p>Delegates persistence to an injected {@link AetherResourceStore};
 * tests inject the in-memory implementation, production a durable one.
 * The watermark id keys the record, so a watermark is stored once.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class AetherDailySummaryStore implements DailySummaryStore {

    private static final ExceptionalListener IGNORE = error -> {
        // Ports expose no listener; failures travel as response values.
    };

    private static final AetherPrincipal PRINCIPAL = AetherPrincipal.service("heed");

    private final AetherResourceStore<DailySummary> store;

    /**
     * Creates a store backed by the given Aether resource store.
     *
     * @param store backing resource store
     * @since 1.0.0
     */
    public AetherDailySummaryStore(final AetherResourceStore<DailySummary> store) {
        this.store = store;
    }

    @Override
    public ExceptionalResponse<DailySummary> append(final DailySummary summary) {
        return store.create(IGNORE, PRINCIPAL, summary, summary.id())
                .then(AetherPersisted::resource);
    }

    @Override
    public ExceptionalResponse<List<DailySummary>> findAll() {
        return store.list(IGNORE, PRINCIPAL)
                .then(persisted -> persisted.stream()
                        .map(AetherPersisted::resource)
                        .toList());
    }
}
