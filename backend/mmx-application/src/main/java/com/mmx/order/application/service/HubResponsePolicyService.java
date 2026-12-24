package com.mmx.order.application.service;

import com.mmx.order.application.port.in.HubResponsePolicyQuery;
import com.mmx.order.domain.model.OrderStatus;

import java.time.Duration;
import java.util.Optional;

public final class HubResponsePolicyService implements HubResponsePolicyQuery {

    private final HubResponseThresholds thresholds;

    public HubResponsePolicyService(HubResponseThresholds thresholds) {
        this.thresholds = thresholds;
    }

    @Override
    public Optional<Duration> overdueAfter(OrderStatus status) {
        return switch (status) {
            case RECEIVED -> Optional.of(thresholds.received());
            case ROUTED -> Optional.of(thresholds.routed());
            case ASSIGNED, EXECUTED, ACCOUNTED, CANCELLED, REJECTED -> Optional.empty();
        };
    }
}
