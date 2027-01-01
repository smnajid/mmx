package com.mmx.order.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;

/** Read-only: rows are written by a native insert and never change. */
@Entity
@Table(name = "routed_order_decision")
public class RoutedOrderDecisionEntity {

    @EmbeddedId
    private RoutedOrderDecisionId id;

    @Column(name = "decision", nullable = false, length = 20)
    private String decision;

    @Column(name = "reason", length = 500)
    private String reason;

    @Column(name = "decided_at", nullable = false)
    private Instant decidedAt;

    protected RoutedOrderDecisionEntity() {}

    public String getDecision() {
        return decision;
    }

    public String getReason() {
        return reason;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }
}
