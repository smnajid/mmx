package com.mmx.order.adapter.in.rest;

import com.mmx.order.adapter.in.rest.mapper.OrderRestMapper;
import com.mmx.order.application.command.UpdateOrderCommand;
import com.mmx.order.application.port.in.AssignOrderUseCase;
import com.mmx.order.application.port.in.CancelOrderUseCase;
import com.mmx.order.application.port.in.DeskOrderQueries;
import com.mmx.order.application.port.in.ExecuteOrderUseCase;
import com.mmx.order.application.port.in.RejectOrderUseCase;
import com.mmx.order.application.port.in.ResolveUserScopeUseCase;
import com.mmx.order.application.port.in.UnassignOrderUseCase;
import com.mmx.order.application.port.in.UpdateAssignedOrderUseCase;
import com.mmx.order.domain.exception.InvalidOrderException;
import com.mmx.order.domain.exception.InvalidStatusTransitionException;
import com.mmx.order.domain.exception.UnauthorizedTraderException;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.Tenor;
import com.mmx.order.domain.model.TraderId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;
@Tag("fast")

@ExtendWith(MockitoExtension.class)
class OrderUpdateControllerTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
    private static final Instant NOW = Instant.parse("2026-05-01T12:00:00Z");

    @Mock
    DeskOrderQueries deskOrderQueries;

    @Mock
    ResolveUserScopeUseCase resolveUserScopeUseCase;

    @Mock
    AssignOrderUseCase assignOrderUseCase;

    @Mock
    UnassignOrderUseCase unassignOrderUseCase;

    @Mock
    ExecuteOrderUseCase executeOrderUseCase;

    @Mock
    CancelOrderUseCase cancelOrderUseCase;

    @Mock
    RejectOrderUseCase rejectOrderUseCase;

    @Mock
    UpdateAssignedOrderUseCase updateAssignedOrderUseCase;

    org.springframework.test.web.servlet.MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        OrderControllerTestSupport.stubDefaultScope(resolveUserScopeUseCase);
        OrderRestMapper mapper = new OrderRestMapper(status -> Optional.of(Duration.ofMinutes(5)));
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
                                        org.mockito.Mockito.mock(
                                                com.mmx.order.application.port.in.ClientOrderQueries.class),
                                        mapper))
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .build();
    }

    @Test
    void putUpdate_returns200_whenSuccessful() throws Exception {
        MoneyMarketOrder order = assignedOrder();
        order.update(new BigDecimal("6000000.00"), null, new TraderId("trader-a"), TODAY, NOW);
        when(updateAssignedOrderUseCase.update(any(UpdateOrderCommand.class))).thenReturn(order);

        mockMvc.perform(
                        put("/api/v1/orders/" + order.getId())
                                .header("X-User-Id", "trader-a")
                                .contentType(APPLICATION_JSON)
                                .content("{\"amount\":6000000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(6000000))
                .andExpect(jsonPath("$.orderId").value(order.getId().toString()));
    }

    @Test
    void putUpdate_returns400_whenNoMutableFields() throws Exception {
        UUID id = UUID.randomUUID();
        when(updateAssignedOrderUseCase.update(any(UpdateOrderCommand.class)))
                .thenThrow(
                        new InvalidOrderException(
                                "At least one of amount or valueDate must be provided"));

        mockMvc.perform(
                        put("/api/v1/orders/" + id)
                                .header("X-User-Id", "trader-a")
                                .contentType(APPLICATION_JSON)
                                .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
    }

    @Test
    void putUpdate_returns403_whenWrongTrader() throws Exception {
        UUID id = UUID.randomUUID();
        when(updateAssignedOrderUseCase.update(any(UpdateOrderCommand.class)))
                .thenThrow(new UnauthorizedTraderException("Only the assigned Trader may update the order"));

        mockMvc.perform(
                        put("/api/v1/orders/" + id)
                                .header("X-User-Id", "intruder")
                                .contentType(APPLICATION_JSON)
                                .content("{\"amount\":6000000}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED_TRADER"));
    }

    @Test
    void putUpdate_returns409_whenWrongStatus() throws Exception {
        UUID id = UUID.randomUUID();
        when(updateAssignedOrderUseCase.update(any(UpdateOrderCommand.class)))
                .thenThrow(new InvalidStatusTransitionException("Order must be in ASSIGNED status to update"));

        mockMvc.perform(
                        put("/api/v1/orders/" + id)
                                .header("X-User-Id", "trader-a")
                                .contentType(APPLICATION_JSON)
                                .content("{\"amount\":6000000}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_STATUS_TRANSITION"));
    }

    @Test
    void putUpdate_returns400_whenInvalidValueDate() throws Exception {
        UUID id = UUID.randomUUID();
        when(updateAssignedOrderUseCase.update(any(UpdateOrderCommand.class)))
                .thenThrow(new InvalidOrderException("ValueDate must be at least today + 2 calendar days"));

        mockMvc.perform(
                        put("/api/v1/orders/" + id)
                                .header("X-User-Id", "trader-a")
                                .contentType(APPLICATION_JSON)
                                .content("{\"valueDate\":\"2026-05-02\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
    }

    private static MoneyMarketOrder assignedOrder() {
        MoneyMarketOrder order =
                MoneyMarketOrder.create(
                        new ExternalOrderReference("REF-UPD-" + UUID.randomUUID()),
                        new LegalEntityCode("LOC"),
                        OrderType.TERM,
                        OrderOperation.SUBSCRIPTION,
                        new PortfolioNumber("PF-1"),
                        "EUR",
                        new BigDecimal("1000000.00"),
                        TODAY.plusDays(3),
                        new BigDecimal("3.25000000"),
                        Tenor._3M, null, null, "BNKCO", "BankCo",
                        TODAY);
        order.assign(new TraderId("trader-a"), NOW);
        return order;
    }
}
