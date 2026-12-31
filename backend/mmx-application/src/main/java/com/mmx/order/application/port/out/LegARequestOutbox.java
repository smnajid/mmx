package com.mmx.order.application.port.out;

import com.mmx.order.domain.model.RoutingId;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The stored Leg A requests of a client deployment: one per remote client-side order, resent until the hub
 * answers or Leg B closes the wait. The stored request is sent as it was built at intake, never rebuilt.
 *
 * <p>Attempt counting and timing are transport metadata owned by the implementation; they never reach the
 * domain.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order.
 */
public interface LegARequestOutbox {

    /**
     * Stores the request of a client-side order, as open. Requires an existing transaction, the one that
     * commits the order. The caller's own first send counts as attempt 1, so the request is next due after
     * the initial backoff from {@code now}.
     */
    void schedule(UUID clientOrderId, RemoteRoutingRequest request, Instant now);

    /**
     * Claims one open request that is due at {@code now}: counts the attempt and moves its due time forward,
     * so that it is not claimed again until then, by this instance or another. The claim has to be committed
     * before the request is sent. Empty when nothing is due.
     */
    Optional<LegARequest> claimNextDue(Instant now);

    /** Ends resending for this routing id. Closing a closed request changes nothing. */
    void close(RoutingId routingId);

    record LegARequest(UUID clientOrderId, RemoteRoutingRequest request) {
        public LegARequest {
            Objects.requireNonNull(clientOrderId, "clientOrderId must not be null");
            Objects.requireNonNull(request, "request must not be null");
        }
    }
}
