package com.mmx.order.application.port.in;

import com.mmx.order.domain.model.OrderStatus;

import java.time.Duration;
import java.util.Optional;

/** Inbound port for how long a client-side order may await its TradingHub before the wait is overdue. */
public interface HubResponsePolicyQuery {

    /** Empty for a status in which an order is not awaiting the hub. */
    Optional<Duration> overdueAfter(OrderStatus status);
}
