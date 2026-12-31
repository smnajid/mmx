package com.mmx.order.application.port.out;

/**
 * The hub answered that it cannot accept this request as sent (HTTP 400). Like every transient failure it is
 * not an answer to leg A: the order stays {@code RECEIVED} and the request is resent. Unlike the others it
 * concerns one request only, the hub being reachable, so it does not count toward opening the circuit.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order.
 */
public final class RemoteRoutingInvalidRequestException extends RemoteRoutingTransientFailureException {

    public RemoteRoutingInvalidRequestException(String message) {
        super(message);
    }

    public RemoteRoutingInvalidRequestException(String message, Throwable cause) {
        super(message, cause);
    }
}
