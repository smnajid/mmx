package com.mmx.order.application.port.out;

/**
 * A leg-A request that got no answer (timeout, 5xx, connection reset, or any status other than the accept
 * and the routing-failure reject). Distinct from a {@link RemoteRoutingResponse}: the client-side order stays
 * {@code RECEIVED} and the stored request is resent. {@code ResilientRemoteRoutingGateway} counts these
 * toward opening the circuit.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal. A definitive
 * {@link RemoteRoutingResponse.Reject} (grant/currency/tenor invalid at the hub) is a business answer and is
 * returned as-is.
 */
public class RemoteRoutingTransientFailureException extends RuntimeException {

    public RemoteRoutingTransientFailureException(String message) {
        super(message);
    }

    public RemoteRoutingTransientFailureException(String message, Throwable cause) {
        super(message, cause);
    }
}
