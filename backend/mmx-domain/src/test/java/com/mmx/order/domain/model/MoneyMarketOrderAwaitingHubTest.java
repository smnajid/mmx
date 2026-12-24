package com.mmx.order.domain.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec: {@code client-order-view} — "Awaiting-hub wait on a client-side order". A routed client-side
 * record awaits its TradingHub while {@code RECEIVED} (leg A unconfirmed) or {@code ROUTED} (leg B
 * pending); the wait began when the order was created.
 */
@Tag("fast")
@DisplayName("Awaiting-hub wait on an order")
class MoneyMarketOrderAwaitingHubTest {

    private static final Instant CREATED_AT = Instant.parse("2026-05-01T08:00:00Z");
    private static final Instant UPDATED_AT = Instant.parse("2026-05-01T11:30:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);

    @Test
    void silentLegA_clientSideOrderStaysReceived_andAwaitsTheHubSinceItsCreation() {
        MoneyMarketOrder client = nativeOrder();
        client.assignRoutingId(RoutingId.fromClientOrderId(client.getId()));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.RECEIVED);
        assertThat(client.awaitingHubSince()).contains(client.getCreatedAt());
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"RECEIVED", "ROUTED"})
    void clientSideOrder_awaitsTheHubSinceCreation_notSinceItsLastUpdate(OrderStatus status) {
        MoneyMarketOrder client = routedOrder(status, null);

        assertThat(client.awaitingHubSince()).contains(CREATED_AT);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"EXECUTED", "ACCOUNTED", "REJECTED", "CANCELLED"})
    void clientSideOrder_withATerminalOutcome_noLongerAwaitsTheHub(OrderStatus status) {
        MoneyMarketOrder client = routedOrder(status, null);

        assertThat(client.awaitingHubSince()).isEmpty();
    }

    @Test
    void hubSideOrder_inReceived_neverAwaitsTheHub() {
        MoneyMarketOrder hub = routedOrder(OrderStatus.RECEIVED, new LegalEntityCode("CGD"));

        assertThat(hub.awaitingHubSince()).isEmpty();
    }

    @Test
    void nativeOrder_withoutRoutingId_neverAwaitsTheHub() {
        assertThat(nativeOrder().awaitingHubSince()).isEmpty();
    }

    private static MoneyMarketOrder nativeOrder() {
        return MoneyMarketOrder.create(
                new ExternalOrderReference("PM-CLIENT-" + UUID.randomUUID()),
                new LegalEntityCode("CGD"),
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                new PortfolioNumber("CGD-PM-77"),
                "EUR",
                new BigDecimal("1000000.00"),
                TODAY.plusDays(5),
                new BigDecimal("3.25"),
                Tenor._3M,
                null,
                null,
                "BNP",
                "BNP via LOC",
                TODAY);
    }

    /** A persisted routed record: client-side when {@code originating} is null, hub-side otherwise. */
    private static MoneyMarketOrder routedOrder(OrderStatus status, LegalEntityCode originating) {
        UUID id = UUID.randomUUID();
        return MoneyMarketOrder.reconstitute(
                id,
                new ExternalOrderReference("PM-CLIENT-" + id),
                new LegalEntityCode(originating == null ? "CGD" : "LOC"),
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                new PortfolioNumber("CGD-PM-77"),
                "EUR",
                new BigDecimal("1000000.00"),
                TODAY.plusDays(5),
                new BigDecimal("3.25"),
                Tenor._3M,
                null,
                null,
                "BNP",
                "BNP via LOC",
                status,
                null,
                null,
                null,
                null,
                null,
                RoutingId.fromClientOrderId(id),
                originating,
                null,
                CREATED_AT,
                UPDATED_AT);
    }
}
