package com.mmx.order.application.service;

import com.mmx.order.application.port.in.OrderPage;
import com.mmx.order.application.port.in.ScopeContext;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.domain.exception.UnauthorizedUserException;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.Role;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("fast")
@ExtendWith(MockitoExtension.class)
class ClientOrderQueryServiceTest {

    static final LegalEntityCode PAR = new LegalEntityCode("PAR");
    static final ScopeContext PAR_CLIENT = new ScopeContext(PAR, Role.CLIENT_REPRESENTATIVE);
    static final ScopeContext LOC_TRADER = new ScopeContext(new LegalEntityCode("LOC"), Role.TRADER);

    @Mock
    OrderRepository orderRepository;

    @InjectMocks
    ClientOrderQueryService subject;

    @Test
    void clientRepresentative_getsOwnLegalEntityOrdersOfType() {
        OrderPage expected = new OrderPage(List.of(), 0, 0, 20);
        when(orderRepository.findClientOrders(PAR, OrderType.TERM, Set.of(), 0, 20)).thenReturn(expected);

        assertThat(subject.listClientOrders(PAR_CLIENT, OrderType.TERM, Set.of(), 0, 20)).isSameAs(expected);
    }

    @Test
    void statusFilter_isPassedThrough() {
        Set<OrderStatus> statuses = Set.of(OrderStatus.ROUTED, OrderStatus.EXECUTED);
        OrderPage expected = new OrderPage(List.of(), 0, 1, 5);
        when(orderRepository.findClientOrders(PAR, OrderType.ON_CALL, statuses, 1, 5)).thenReturn(expected);

        assertThat(subject.listClientOrders(PAR_CLIENT, OrderType.ON_CALL, statuses, 1, 5)).isSameAs(expected);
    }

    @Test
    void trader_isForbidden() {
        assertThatThrownBy(() -> subject.listClientOrders(LOC_TRADER, OrderType.TERM, Set.of(), 0, 20))
                .isInstanceOf(UnauthorizedUserException.class);
        verifyNoInteractions(orderRepository);
    }

    @Test
    void invalidPaging_isRejected() {
        assertThatThrownBy(() -> subject.listClientOrders(PAR_CLIENT, OrderType.TERM, Set.of(), -1, 20))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> subject.listClientOrders(PAR_CLIENT, OrderType.TERM, Set.of(), 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        verify(orderRepository, never()).findClientOrders(PAR, OrderType.TERM, Set.of(), 0, 0);
    }
}
