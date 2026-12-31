package com.mmx.order.application.support;

import com.mmx.order.application.port.out.UnitOfWork;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * In-memory {@link UnitOfWork} with rollback: each enlisted store hands out a snapshot when the outermost unit
 * starts, and the snapshot is restored when the block throws.
 */
public final class InMemoryUnitOfWork implements UnitOfWork {

    private final List<Supplier<Runnable>> participants = new ArrayList<>();
    private int depth;
    private int started;

    /** @param snapshot captures the store's current state and returns what puts it back */
    public void enlist(Supplier<Runnable> snapshot) {
        participants.add(snapshot);
    }

    @Override
    public <T> T execute(Supplier<T> work) {
        if (depth > 0) {
            return work.get();
        }
        List<Runnable> restores = participants.stream().map(Supplier::get).toList();
        depth++;
        started++;
        try {
            return work.get();
        } catch (RuntimeException | Error failure) {
            restores.forEach(Runnable::run);
            throw failure;
        } finally {
            depth--;
        }
    }

    public boolean isActive() {
        return depth > 0;
    }

    /** How many outermost units of work were opened. */
    public int started() {
        return started;
    }
}
