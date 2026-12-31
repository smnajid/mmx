package com.mmx.order.domain.exception;

/**
 * Signals that inserting a new client-side order collided with intake idempotency, the unique index on
 * {@code (legal_entity_code, external_order_reference)}: another submission of the same reference was saved
 * first.
 *
 * <p>Spec: {@code money-market-order-lifecycle} — intake idempotency by external reference. The persistence
 * adapter translates exactly that violation into this exception, and intake answers it as a duplicate.
 */
public final class DuplicateClientOrderException extends RuntimeException {

    public DuplicateClientOrderException(String message, Throwable cause) {
        super(message, cause);
    }
}
