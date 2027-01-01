package com.mmx.order.application.port.out;

import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.RoutingId;

import java.time.Instant;
import java.util.Optional;

/**
 * The hub's one durable decision, accept or refusal, per routed order.
 *
 * <p>Spec: {@code order-routing} — the hub keeps one decision per routed order.
 */
public interface RoutedOrderDecisions {

    /**
     * Records the decision, unless one already stands for this routed order; that one is then returned. A
     * concurrent call for the same routed order waits until the transaction that recorded first ends. Requires
     * an existing transaction: the decision commits or rolls back with it.
     */
    Optional<RemoteRoutingResponse> recordUnlessDecided(
            LegalEntityCode originatingLegalEntityCode,
            RoutingId routingId,
            RemoteRoutingResponse decision,
            Instant decidedAt);
}
