package com.mmx.order.application.port.in;

import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;

import java.util.Set;

/** Inbound port for a ClientRepresentative's read-only view of its own TradingClient's orders. */
public interface ClientOrderQueries {

    /** An empty {@code statuses} set means all statuses. */
    OrderPage listClientOrders(ScopeContext scope, OrderType orderType, Set<OrderStatus> statuses, int page, int size);
}
