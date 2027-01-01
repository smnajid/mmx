package com.mmx.order.application.port.in;

/**
 * Resends the stored Leg A requests of a client deployment that are due, driven by the stored requests and
 * never by a scan of orders. A request whose order is no longer {@code RECEIVED} is closed without being sent.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order.
 */
public interface ResendLegAUseCase {

    /**
     * Handles at most {@code maxRequests} due requests. Stops early when nothing is due, or when sending is
     * suspended because the circuit is open.
     */
    void resendDue(int maxRequests);
}
