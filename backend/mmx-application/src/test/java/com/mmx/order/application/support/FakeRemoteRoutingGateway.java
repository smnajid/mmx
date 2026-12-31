package com.mmx.order.application.support;

import com.mmx.order.application.port.out.RemoteRoutingGateway;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Programmable hub: accepts by default. Records every request and whether a unit of work was active while it
 * was "on the wire".
 */
public final class FakeRemoteRoutingGateway implements RemoteRoutingGateway {

    private final InMemoryUnitOfWork unitOfWork;
    private final List<RemoteRoutingRequest> requests = new ArrayList<>();
    private Function<RemoteRoutingRequest, RemoteRoutingResponse> behaviour =
            request -> new RemoteRoutingResponse.Accept(Instant.parse("2026-05-01T12:00:00Z"));
    private boolean calledInsideUnitOfWork;

    public FakeRemoteRoutingGateway(InMemoryUnitOfWork unitOfWork) {
        this.unitOfWork = unitOfWork;
    }

    public void behaveAs(Function<RemoteRoutingRequest, RemoteRoutingResponse> behaviour) {
        this.behaviour = behaviour;
    }

    public void answer(RemoteRoutingResponse response) {
        behaveAs(request -> response);
    }

    public void fail(RuntimeException failure) {
        behaveAs(request -> {
            throw failure;
        });
    }

    @Override
    public RemoteRoutingResponse route(RemoteRoutingRequest request) {
        requests.add(request);
        calledInsideUnitOfWork |= unitOfWork.isActive();
        return behaviour.apply(request);
    }

    public List<RemoteRoutingRequest> requests() {
        return requests;
    }

    public boolean calledInsideUnitOfWork() {
        return calledInsideUnitOfWork;
    }
}
