package com.mmx.order.domain.exception;

/**
 * Signals that a hub-side routed order insert collided with the cross-org idempotency constraint —
 * the partial unique index {@code uq_money_market_order_routing_hub_pair} on
 * {@code (originating_legal_entity_code, routing_id) WHERE originating_legal_entity_code IS NOT NULL}.
 *
 * <p>Spec: {@code order-routing} — cross-boundary correlation and idempotency. The index is a last
 * safeguard behind the hub's one decision per routed order: nothing catches this, so the request gets no
 * answer and the client deployment resends it. The persistence adapter translates the DB unique-violation
 * into this domain exception (the application layer is framework-free and never sees a
 * {@code DataIntegrityViolationException}).
 */
public final class DuplicateRoutedHubOrderException extends RuntimeException {

    public DuplicateRoutedHubOrderException(String message) {
        super(message);
    }

    public DuplicateRoutedHubOrderException(String message, Throwable cause) {
        super(message, cause);
    }
}
