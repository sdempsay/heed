package org.dempsay.heed.store;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.dempsay.aether.api.access.AetherPrincipal;
import org.dempsay.aether.api.failure.AetherException;
import org.dempsay.aether.api.failure.AetherFailure;
import org.dempsay.aether.api.store.AetherPersisted;
import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.heed.api.CheckInEntry;
import org.dempsay.heed.core.port.CheckInEntryStore;
import org.dempsay.utils.exceptional.api.ExceptionalListener;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Aether-backed implementation of {@link CheckInEntryStore}.
 *
 * <p>Delegates persistence to an injected {@link AetherResourceStore};
 * tests inject the in-memory implementation, production a durable one.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class AetherCheckInEntryStore implements CheckInEntryStore {

    private static final ExceptionalListener IGNORE = error -> {
        // Ports expose no listener; failures travel as response values.
    };

    private static final AetherPrincipal PRINCIPAL = AetherPrincipal.service("heed");

    private final AetherResourceStore<CheckInEntry> store;

    /**
     * Creates a store backed by the given Aether resource store.
     *
     * @param store backing resource store
     * @since 1.0.0
     */
    public AetherCheckInEntryStore(final AetherResourceStore<CheckInEntry> store) {
        this.store = store;
    }

    @Override
    public ExceptionalResponse<CheckInEntry> append(final CheckInEntry entry) {
        return store.create(IGNORE, PRINCIPAL, entry, entry.id())
                .then(AetherPersisted::resource);
    }

    @Override
    public ExceptionalResponse<List<CheckInEntry>> findAll() {
        return store.list(IGNORE, PRINCIPAL)
                .then(persisted -> persisted.stream()
                        .map(AetherPersisted::resource)
                        .toList());
    }

    @Override
    public ExceptionalResponse<List<CheckInEntry>> findById(final String id) {
        final AtomicReference<Exception> failure = new AtomicReference<>();
        final ExceptionalResponse<AetherPersisted<CheckInEntry>> found =
                store.read(failure::set, PRINCIPAL, id);
        if (found.wasNoError()) {
            return ExceptionalResponse.success(List.of(found.response().resource()));
        }
        // A missing id is an empty success per the port contract; any
        // other failure propagates so callers never mistake it for one.
        if (failure.get() instanceof AetherException aether
                && aether.failure() == AetherFailure.NotFound) {
            return ExceptionalResponse.success(List.of());
        }
        return ExceptionalResponse.failure();
    }
}
