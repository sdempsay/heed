package org.dempsay.pulse;

import java.util.List;

import org.dempsay.aether.api.access.AetherPrincipal;
import org.dempsay.aether.api.store.AetherPersisted;
import org.dempsay.aether.api.store.AetherResourceStore;
import org.dempsay.utils.exceptional.api.ExceptionalListener;
import org.dempsay.utils.exceptional.api.ExceptionalResponse;

/**
 * Aether-backed implementation of {@link PromptReplyStore}.
 *
 * <p>Delegates persistence to an injected {@link AetherResourceStore};
 * tests inject the in-memory implementation, production a durable one.
 *
 * @author Shawn Dempsay {@literal <shawn@dempsay.org>}
 * @since 1.0.0
 */
public final class AetherPromptReplyStore implements PromptReplyStore {

    private static final ExceptionalListener IGNORE = error -> {
        // Ports expose no listener; failures travel as response values.
    };

    private static final AetherPrincipal PRINCIPAL = AetherPrincipal.service("heed");

    private final AetherResourceStore<PromptReply> store;

    /**
     * Creates a store backed by the given Aether resource store.
     *
     * @param store backing resource store
     * @since 1.0.0
     */
    public AetherPromptReplyStore(final AetherResourceStore<PromptReply> store) {
        this.store = store;
    }

    @Override
    public ExceptionalResponse<PromptReply> append(final PromptReply reply) {
        return store.create(IGNORE, PRINCIPAL, reply, reply.id())
                .then(AetherPersisted::resource);
    }

    @Override
    public ExceptionalResponse<List<PromptReply>> findAll() {
        return store.list(IGNORE, PRINCIPAL)
                .then(persisted -> persisted.stream()
                        .map(AetherPersisted::resource)
                        .toList());
    }

    @Override
    public ExceptionalResponse<List<PromptReply>> findById(final String id) {
        return store.list(IGNORE, PRINCIPAL)
                .then(persisted -> persisted.stream()
                        .map(AetherPersisted::resource)
                        .filter(reply -> reply.id().equals(id))
                        .toList());
    }
}
