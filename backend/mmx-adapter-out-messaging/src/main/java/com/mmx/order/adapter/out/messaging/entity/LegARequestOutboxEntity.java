package com.mmx.order.adapter.out.messaging.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One stored leg-A request of a client deployment, keyed by its routing id. */
@Entity
@Table(name = "leg_a_request_outbox")
public class LegARequestOutboxEntity {

    private static final String PENDING = "PENDING";
    private static final String CLOSED = "CLOSED";

    @Id
    @Column(name = "routing_id")
    private UUID routingId;

    @Column(name = "client_order_id")
    private UUID clientOrderId;

    @Column(name = "payload")
    private String payload;

    @Column(name = "status")
    private String status;

    @Column(name = "attempts")
    private int attempts;

    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "created_at")
    private Instant createdAt;

    protected LegARequestOutboxEntity() {}

    /** An open request whose first attempt is the one its caller makes at {@code createdAt}. */
    public LegARequestOutboxEntity(
            UUID routingId, UUID clientOrderId, String payload, Instant createdAt, Instant nextAttemptAt) {
        this.routingId = routingId;
        this.clientOrderId = clientOrderId;
        this.payload = payload;
        this.status = PENDING;
        this.attempts = 1;
        this.lastAttemptAt = createdAt;
        this.nextAttemptAt = nextAttemptAt;
        this.createdAt = createdAt;
    }

    public UUID getRoutingId() { return routingId; }
    public UUID getClientOrderId() { return clientOrderId; }
    public String getPayload() { return payload; }
    public String getStatus() { return status; }
    public int getAttempts() { return attempts; }
    public Instant getLastAttemptAt() { return lastAttemptAt; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public Instant getCreatedAt() { return createdAt; }

    public void recordAttempt(Instant attemptedAt, Instant nextAttemptAt) {
        this.attempts++;
        this.lastAttemptAt = attemptedAt;
        this.nextAttemptAt = nextAttemptAt;
    }

    /**
     * Takes back the claim that counted {@code attempt}, leaving the request due at {@code dueAt} again. Nothing
     * changes when the request is closed or was claimed again since.
     */
    public void handBack(int attempt, Instant dueAt) {
        if (PENDING.equals(status) && attempts == attempt) {
            this.attempts--;
            this.nextAttemptAt = dueAt;
        }
    }

    public void close() {
        this.status = CLOSED;
    }
}
