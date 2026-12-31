package com.mmx.order.application.service;

import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.OperationalSignalPort;
import com.mmx.order.application.port.out.RemoteRoutingCircuitOpenException;
import com.mmx.order.application.port.out.RemoteRoutingCircuitPolicy;
import com.mmx.order.application.port.out.RemoteRoutingGateway;
import com.mmx.order.application.port.out.RemoteRoutingInvalidRequestException;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RemoteRoutingTransientFailureException;

import java.time.Instant;

/**
 * Leg-A circuit breaker around a {@link RemoteRoutingGateway}. One call makes at most one delegate call:
 * resending is owned by the stored requests, not by this gateway.
 *
 * <p>After {@link RemoteRoutingCircuitPolicy#failureThreshold()} consecutive unanswered requests the circuit
 * opens: the operational signal is emitted and calls fail fast with
 * {@link RemoteRoutingCircuitOpenException}. Once {@link RemoteRoutingCircuitPolicy#recoveryDuration()} has
 * passed, exactly one caller is let through as a probe; an answer closes the circuit, silence reopens it. A
 * {@link RemoteRoutingInvalidRequestException} concerns one request, so it does not count, and on a probe it
 * shows the hub is reachable.
 *
 * <p>Thread-safe: request threads and the resend relay share one instance. The delegate is called without
 * holding the lock.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order.
 */
public final class ResilientRemoteRoutingGateway implements RemoteRoutingGateway {

    private final RemoteRoutingGateway delegate;
    private final Clock clock;
    private final OperationalSignalPort signalPort;
    private final RemoteRoutingCircuitPolicy policy;

    private State state = State.CLOSED;
    private int consecutiveFailures = 0;
    private Instant openedAt;

    public ResilientRemoteRoutingGateway(
            RemoteRoutingGateway delegate,
            Clock clock,
            OperationalSignalPort signalPort,
            RemoteRoutingCircuitPolicy policy) {
        this.delegate = delegate;
        this.clock = clock;
        this.signalPort = signalPort;
        this.policy = policy;
    }

    @Override
    public RemoteRoutingResponse route(RemoteRoutingRequest request) {
        boolean probe = admit(request);
        try {
            RemoteRoutingResponse response = delegate.route(request);
            close();
            return response;
        } catch (RemoteRoutingInvalidRequestException invalid) {
            if (probe) {
                close();
            }
            throw invalid;
        } catch (RemoteRoutingTransientFailureException silence) {
            if (recordSilence(request, probe)) {
                throw new RemoteRoutingCircuitOpenException(
                        "Remote routing circuit opened for " + request.originatingLegalEntityCode()
                                + "; client-side order stays RECEIVED",
                        silence);
            }
            throw silence;
        } catch (RuntimeException | Error unexpected) {
            if (probe) {
                releaseProbe();
            }
            throw unexpected;
        }
    }

    /** Refuses the call while the circuit is open; returns whether this call is the half-open probe. */
    private synchronized boolean admit(RemoteRoutingRequest request) {
        if (state == State.CLOSED) {
            return false;
        }
        if (state == State.HALF_OPEN || clock.now().isBefore(openedAt.plus(policy.recoveryDuration()))) {
            throw new RemoteRoutingCircuitOpenException(
                    "Remote routing circuit is open for " + request.originatingLegalEntityCode()
                            + "; client-side order stays RECEIVED");
        }
        state = State.HALF_OPEN;
        return true;
    }

    private synchronized void close() {
        state = State.CLOSED;
        consecutiveFailures = 0;
    }

    /**
     * Returns whether this silence opened the circuit. A late failure of a request sent before the circuit
     * opened changes nothing.
     */
    private synchronized boolean recordSilence(RemoteRoutingRequest request, boolean probe) {
        consecutiveFailures++;
        if (!probe && (state != State.CLOSED || consecutiveFailures < policy.failureThreshold())) {
            return false;
        }
        state = State.OPEN;
        openedAt = clock.now();
        signalPort.emitRemoteRoutingCircuitOpen(request, consecutiveFailures, openedAt);
        return true;
    }

    /** The probe ended without telling anything about the hub: the next caller probes instead. */
    private synchronized void releaseProbe() {
        state = State.OPEN;
    }

    private enum State {
        CLOSED,
        OPEN,
        HALF_OPEN
    }
}
