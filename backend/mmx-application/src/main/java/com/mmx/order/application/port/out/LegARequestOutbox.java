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
     * before the request is sent. The request that has been due the longest comes first. Empty when nothing is
     * due.
     */
    Optional<Claim> claimNextDue(Instant now);

    /**
     * Hands back a claim whose request was not sent: it gets back the due time and attempt count it had before,
     * so it keeps its turn. A claim that is no longer the latest one on an open request changes nothing.
     */
    void release(Claim claim);

    /** Ends resending for this routing id. Closing a closed request changes nothing. */
    void close(RoutingId routingId);

    /**
     * One claimed request. {@code attempt} is the number this claim counted, and {@code dueAt} the time the
     * request was due before it.
     */
    record Claim(UUID clientOrderId, RemoteRoutingRequest request, int attempt, Instant dueAt) {
        public Claim {
            Objects.requireNonNull(clientOrderId, "clientOrderId must not be null");
            Objects.requireNonNull(request, "request must not be null");
            Objects.requireNonNull(dueAt, "dueAt must not be null");
        }
    }
}
