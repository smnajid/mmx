package com.mmx.order.application.service;

import com.mmx.order.application.port.in.ClientOrderQueries;
import com.mmx.order.application.port.in.OrderPage;
import com.mmx.order.application.port.in.ScopeContext;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.domain.exception.UnauthorizedUserException;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.Role;

import java.util.Set;

public final class ClientOrderQueryService implements ClientOrderQueries {

    private final OrderRepository orderRepository;

    public ClientOrderQueryService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Override
    public OrderPage listClientOrders(
            ScopeContext scope, OrderType orderType, Set<OrderStatus> statuses, int page, int size) {
        if (scope.role() != Role.CLIENT_REPRESENTATIVE) {
            throw new UnauthorizedUserException("Client order list requires the CLIENT_REPRESENTATIVE role");
        }
        if (page < 0) {
            throw new IllegalArgumentException("page must be non-negative");
        }
        if (size <= 0) {
            throw new IllegalArgumentException("size must be positive");
        }
        return orderRepository.findClientOrders(scope.legalEntityCode(), orderType, statuses, page, size);
    }
}
