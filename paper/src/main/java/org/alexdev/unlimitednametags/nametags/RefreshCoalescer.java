package org.alexdev.unlimitednametags.nametags;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/** Per-owner coalesced refresh requests. Never blocks the caller. */
final class RefreshCoalescer {

    private final Executor executor;
    private final BiConsumer<UUID, Boolean> action;
    private final ConcurrentHashMap<UUID, Boolean> pending = new ConcurrentHashMap<>();
    private final Set<UUID> drainScheduled = ConcurrentHashMap.newKeySet();

    RefreshCoalescer(@NotNull Executor executor, @NotNull BiConsumer<UUID, Boolean> action) {
        this.executor = executor;
        this.action = action;
    }

    /** Records a request; force is OR-merged. If urgent and no drain for id is already scheduled, schedules exactly one drain on the executor. */
    void request(@NotNull UUID id, boolean force, boolean urgent) {
        pending.merge(id, force, Boolean::logicalOr);
        if (urgent && drainScheduled.add(id)) {
            try {
                executor.execute(() -> drain(id));
            } catch (RuntimeException e) {
                // Callers are tick threads; a rejecting scheduler (e.g. plugin disabling) leaves the request to the sweep.
                drainScheduled.remove(id);
            }
        }
    }

    /** Removes and returns the pending request: null = none, TRUE = forced, FALSE = normal. Used by the periodic sweep, which then serves it itself. */
    @Nullable
    Boolean consume(@NotNull UUID id) {
        return pending.remove(id);
    }

    /** Drops pending requests whose id fails keep. */
    void prune(@NotNull Predicate<UUID> keep) {
        pending.keySet().removeIf(id -> !keep.test(id));
    }

    boolean isPending(@NotNull UUID id) {
        return pending.containsKey(id);
    }

    int pendingCount() {
        return pending.size();
    }

    private void drain(@NotNull UUID id) {
        drainScheduled.remove(id);
        final Boolean force = pending.remove(id);
        if (force != null) {
            action.accept(id, force);
        }
    }
}
