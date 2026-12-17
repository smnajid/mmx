package com.mmx.order.adapter.out.messaging;

import com.mmx.order.domain.exception.RoutedOrderPairIntegrityException;

/**
 * Pure classification of a failed leg-B record (spec {@code order-routing}). Walks the cause chain
 * because the listener container wraps the application exception (e.g. in a
 * {@code ListenerExecutionFailedException}). Anything not recognised is {@code TRANSIENT}: the safe
 * default is to retry, never to quarantine or skip.
 */
public final class RoutingOutcomeFailureClassifier {

    private RoutingOutcomeFailureClassifier() {}

    public static RoutingOutcomeFailureClass classify(Throwable failure) {
        Throwable classified = classifiedCause(failure);
        if (classified instanceof MalformedRoutingOutcomeException) {
            return RoutingOutcomeFailureClass.MALFORMED_PAYLOAD;
        }
        if (classified instanceof RoutedOrderPairIntegrityException) {
            return RoutingOutcomeFailureClass.PAIR_INTEGRITY;
        }
        return RoutingOutcomeFailureClass.TRANSIENT;
    }

    /** The first exception in the cause chain that decides the class, or {@code null} (transient). */
    static Throwable classifiedCause(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof MalformedRoutingOutcomeException || t instanceof RoutedOrderPairIntegrityException) {
                return t;
            }
        }
        return null;
    }
}
