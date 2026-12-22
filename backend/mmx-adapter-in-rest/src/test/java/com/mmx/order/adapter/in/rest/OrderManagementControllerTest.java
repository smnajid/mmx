package com.mmx.order.adapter.in.rest;

import com.mmx.order.adapter.in.rest.mapper.OrderRestMapper;
import com.mmx.order.application.port.in.AssignOrderUseCase;
import com.mmx.order.application.port.in.CancelOrderUseCase;
import com.mmx.order.application.port.in.ClientOrderQueries;
import com.mmx.order.application.port.in.DeskOrderQueries;
import com.mmx.order.application.port.in.ExecuteOrderUseCase;
import com.mmx.order.application.port.in.OrderPage;
import com.mmx.order.application.port.in.RejectOrderUseCase;
import com.mmx.order.application.port.in.ResolveUserScopeUseCase;
import com.mmx.order.application.port.in.ScopeContext;
import com.mmx.order.application.port.in.UnassignOrderUseCase;
import com.mmx.order.application.port.in.UpdateAssignedOrderUseCase;
import com.mmx.order.domain.exception.UnauthorizedUserException;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

@Tag("fast")
@ExtendWith(MockitoExtension.class)
class OrderManagementControllerTest {

    static final ScopeContext PAR_CLIENT = new ScopeContext(new LegalEntityCode("PAR"), Role.CLIENT_REPRESENTATIVE);

    @Mock DeskOrderQueries deskOrderQueries;
    @Mock ResolveUserScopeUseCase resolveUserScopeUseCase;
    @Mock AssignOrderUseCase assignOrderUseCase;
    @Mock UnassignOrderUseCase unassignOrderUseCase;
    @Mock ExecuteOrderUseCase executeOrderUseCase;
    @Mock CancelOrderUseCase cancelOrderUseCase;
    @Mock RejectOrderUseCase rejectOrderUseCase;
    @Mock UpdateAssignedOrderUseCase updateAssignedOrderUseCase;
    @Mock ClientOrderQueries clientOrderQueries;

    MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc =
                standaloneSetup(
                                new OrderManagementController(
                                        deskOrderQueries,
                                        resolveUserScopeUseCase,
                                        assignOrderUseCase,
                                        unassignOrderUseCase,
                                        executeOrderUseCase,
                                        cancelOrderUseCase,
                                        rejectOrderUseCase,
                                        updateAssignedOrderUseCase,
                                        clientOrderQueries,
                                        new OrderRestMapper(status -> Optional.of(Duration.ofMinutes(5)))))
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .build();
        when(resolveUserScopeUseCase.resolve(any())).thenReturn(PAR_CLIENT);
    }

    @Test
    void listClientOrders_mapsQueryIncludingRepeatedStatus() throws Exception {
        when(clientOrderQueries.listClientOrders(any(), any(), any(), eq(1), eq(5)))
                .thenReturn(new OrderPage(List.of(), 0, 1, 5));

        mockMvc.perform(
                        get("/api/v1/orders/client")
                                .header("X-User-Id", "demo-trader")
                                .param("orderType", "TERM")
                                .param("status", "ROUTED", "EXECUTED")
                                .param("page", "1")
                                .param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(5));

        verify(clientOrderQueries)
                .listClientOrders(
                        PAR_CLIENT, OrderType.TERM, Set.of(OrderStatus.ROUTED, OrderStatus.EXECUTED), 1, 5);
    }

    @Test
    void listClientOrders_withoutStatus_passesEmptyFilter() throws Exception {
        when(clientOrderQueries.listClientOrders(any(), any(), any(), eq(0), eq(20)))
                .thenReturn(new OrderPage(List.of(), 0, 0, 20));

        mockMvc.perform(get("/api/v1/orders/client").header("X-User-Id", "u").param("orderType", "ON_CALL"))
                .andExpect(status().isOk());

        verify(clientOrderQueries).listClientOrders(PAR_CLIENT, OrderType.ON_CALL, Set.of(), 0, 20);
    }

    @Test
    void listClientOrders_forTrader_is403() throws Exception {
        when(clientOrderQueries.listClientOrders(any(), any(), any(), eq(0), eq(20)))
                .thenThrow(new UnauthorizedUserException("Client order list requires the CLIENT_REPRESENTATIVE role"));

        mockMvc.perform(get("/api/v1/orders/client").header("X-User-Id", "u").param("orderType", "TERM"))
                .andExpect(status().isForbidden());
    }
}
