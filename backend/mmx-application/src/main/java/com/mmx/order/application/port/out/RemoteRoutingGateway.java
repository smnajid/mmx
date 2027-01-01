package com.mmx.order.application.port.out;

/**
 * CGEG's leg-A outbound port — sends a {@link RemoteRoutingRequest} to the connected hub
 * deployment's inbound REST endpoint and returns the {@link RemoteRoutingResponse}. One call sends at most
 * one request; resending is owned by {@link LegARequestOutbox}.
 *
 * <p>Spec: {@code order-routing} — cross-org routing transport backbone. The caller observes only:
 * <ul>
 *   <li>a confirmed accept/reject ({@link RemoteRoutingResponse}) — flips the client-side order; or
 *   <li>an exception — silence is never terminal, the order stays {@code Received}:
 *       {@link RemoteRoutingTransientFailureException} when the request was sent and got no answer,
 *       {@link RemoteRoutingCircuitOpenException} when it was not sent.
 * </ul>
 *
 * <p>Adapter placement: REST client adapter in {@code mmx-adapter-out-integration}; selected when
 * the connected hub is remote ({@code isRemoteHub}).
 */
public interface RemoteRoutingGateway {

    RemoteRoutingResponse route(RemoteRoutingRequest request);
}
