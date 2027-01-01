package com.mmx.order.config;

import com.mmx.order.application.port.out.UnitOfWork;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/**
 * {@link UnitOfWork} over Spring's {@link TransactionTemplate}: the default {@code REQUIRED} propagation makes a
 * nested unit join the running transaction, and an unchecked failure rolls it back.
 */
class TransactionTemplateUnitOfWork implements UnitOfWork {

    private final TransactionTemplate transactionTemplate;

    TransactionTemplateUnitOfWork(TransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public <T> T execute(Supplier<T> work) {
        return transactionTemplate.execute(status -> work.get());
    }
}
