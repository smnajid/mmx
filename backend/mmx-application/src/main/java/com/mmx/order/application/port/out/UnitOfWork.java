package com.mmx.order.application.port.out;

import java.util.function.Supplier;

/**
 * Runs a block of work in one transaction, for application services that need to decide where a transaction
 * starts and ends, in particular so that no remote call runs inside one.
 *
 * <p>The transaction commits when the block returns. When the block throws, it is rolled back and the same
 * exception is rethrown. A call made inside a running unit of work joins it.
 */
public interface UnitOfWork {

    <T> T execute(Supplier<T> work);

    default void run(Runnable work) {
        execute(() -> {
            work.run();
            return null;
        });
    }
}
