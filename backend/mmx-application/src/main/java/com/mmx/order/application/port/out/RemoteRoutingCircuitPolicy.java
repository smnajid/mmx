package com.mmx.order.application.port.out;

import java.time.Duration;
import java.util.Objects;

/**
 * Configuration of the leg-A circuit breaker.
 *
 * <ul>
 *   <li>{@code failureThreshold} — consecutive unanswered requests at which the circuit opens.
 *   <li>{@code recoveryDuration} — how long it stays open before one probe request is let through.
 * </ul>
 *
 * <p>Resending itself is not configured here: the stored leg-A requests own it
 * ({@link LegARequestOutbox}).
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order.
 */
public record RemoteRoutingCircuitPolicy(int failureThreshold, Duration recoveryDuration) {

    public RemoteRoutingCircuitPolicy {
        Objects.requireNonNull(recoveryDuration, "recoveryDuration must not be null");
        if (failureThreshold < 1) {
            throw new IllegalArgumentException("failureThreshold must be >= 1");
        }
        if (recoveryDuration.isNegative() || recoveryDuration.isZero()) {
            throw new IllegalArgumentException("recoveryDuration must be positive");
        }
    }
}
