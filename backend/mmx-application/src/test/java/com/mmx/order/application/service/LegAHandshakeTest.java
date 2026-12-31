package com.mmx.order.application.service;

import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.RemoteRoutingCircuitOpenException;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RemoteRoutingTransientFailureException;
import com.mmx.order.application.support.FakeRemoteRoutingGateway;
import com.mmx.order.application.support.InMemoryLegARequestOutbox;
import com.mmx.order.application.support.InMemoryOrderRepository;
import com.mmx.order.application.support.InMemoryUnitOfWork;
import com.mmx.order.application.support.RecordingAuditLogger;
import com.mmx.order.domain.exception.OrderNotFoundException;
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.DealingReference;
import com.mmx.order.domain.model.ExecutionDetails;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RejectionOrigin;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * One Leg A request and what its answer does to the client-side order.
 *
 * <p>Spec: {@code order-routing} — a status set by leg B takes precedence over leg A; silence is never
 * terminal; an order routed or refused is audited exactly once.
 */
@Tag("fast")
class LegAHandshakeTest {

    private static final Instant NOW = Instant.parse("2026-05-01T12:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
    private static final LegalEntityCode CGD = new LegalEntityCode("CGD");
    private static final Clock CLOCK = () -> NOW;

    private final InMemoryUnitOfWork unitOfWork = new InMemoryUnitOfWork();
    private final InMemoryOrderRepository orders = new InMemoryOrderRepository(unitOfWork);
    private final InMemoryLegARequestOutbox outbox = new InMemoryLegARequestOutbox(unitOfWork);
    private final RecordingAuditLogger audit = new RecordingAuditLogger(unitOfWork);
    private final FakeRemoteRoutingGateway gateway = new FakeRemoteRoutingGateway(unitOfWork);
    private final LegAHandshake subject = new LegAHandshake(gateway, orders, outbox, unitOfWork, audit, CLOCK);

    private MoneyMarketOrder order;
    private RoutingId routingId;
    private RemoteRoutingRequest request;

    @BeforeEach
    void storeAReceivedOrderWithItsRequest() {
        order = clientOrder();
        routingId = RoutingId.fromClientOrderId(order.getId());
        order.assignRoutingId(routingId);
        request = requestFor(routingId);
        unitOfWork.run(() -> {
            orders.saveNewClientOrder(order);
            outbox.schedule(order.getId(), request, NOW);
        });
    }

    @Test
    void accept_routesAReceivedOrder_closesTheRequest_andAuditsOnce() {
        gateway.answer(new RemoteRoutingResponse.Accept(NOW));

        LegAHandshake.Outcome outcome = subject.attempt(order.getId(), request);

        assertThat(outcome).isEqualTo(LegAHandshake.Outcome.ANSWERED);
        assertThat(orders.only().getStatus()).isEqualTo(OrderStatus.ROUTED);
        assertThat(orders.only().getRoutingId()).isEqualTo(routingId);
        assertThat(outbox.row(routingId).open()).isFalse();
        assertThat(audit.entries())
                .containsExactly(
                        new RecordingAuditLogger.Entry(order.getId(), "ORDER_ROUTED", "PORTFOLIO_MANAGEMENT"));
        assertThat(orders.lockedReads()).containsExactly(order.getId());
    }

    @Test
    void refusal_rejectsAReceivedOrderWithTheHubReason_closesTheRequest_andAuditsOnce() {
        gateway.answer(new RemoteRoutingResponse.Reject("Delegated grant validation failed"));

        LegAHandshake.Outcome outcome = subject.attempt(order.getId(), request);

        assertThat(outcome).isEqualTo(LegAHandshake.Outcome.ANSWERED);
        assertThat(orders.only().getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(orders.only().getRejectionReason()).isEqualTo("Delegated grant validation failed");
        assertThat(orders.only().getRejectionOrigin()).isEqualTo(RejectionOrigin.ROUTING_FAILURE);
        assertThat(outbox.row(routingId).open()).isFalse();
        assertThat(audit.entries())
                .containsExactly(new RecordingAuditLogger.Entry(
                        order.getId(), "ORDER_ROUTING_REJECTED", "PORTFOLIO_MANAGEMENT"));
    }

    @Test
    void silence_changesNothing_andLeavesTheRequestOpen() {
        gateway.fail(new RemoteRoutingTransientFailureException("read timed out"));

        LegAHandshake.Outcome outcome = subject.attempt(order.getId(), request);

        assertThat(outcome).isEqualTo(LegAHandshake.Outcome.UNANSWERED);
        assertUntouchedAndOpen();
    }

    @Test
    void openCircuit_changesNothing_andLeavesTheRequestOpen() {
        gateway.fail(new RemoteRoutingCircuitOpenException("circuit open"));

        LegAHandshake.Outcome outcome = subject.attempt(order.getId(), request);

        assertThat(outcome).isEqualTo(LegAHandshake.Outcome.CIRCUIT_OPEN);
        assertUntouchedAndOpen();
    }

    @ParameterizedTest
    @CsvSource({
        "ROUTED,    true",
        "ROUTED,    false",
        "EXECUTED,  true",
        "EXECUTED,  false",
        "CANCELLED, true",
        "CANCELLED, false",
        "REJECTED,  true",
        "REJECTED,  false"
    })
    void anAnswerForAnOrderLegBAlreadyMoved_onlyClosesTheRequest(OrderStatus movedByLegB, boolean accept) {
        gateway.behaveAs(sent -> {
            legBMoves(movedByLegB);
            return accept
                    ? new RemoteRoutingResponse.Accept(NOW)
                    : new RemoteRoutingResponse.Reject("late refusal");
        });

        subject.attempt(order.getId(), request);

        MoneyMarketOrder stored = orders.only();
        assertThat(stored.getStatus()).isEqualTo(movedByLegB);
        assertThat(stored.getRejectionReason())
                .isEqualTo(movedByLegB == OrderStatus.REJECTED ? "Rejected by the trader" : null);
        assertThat(stored.getRejectionOrigin())
                .isEqualTo(movedByLegB == OrderStatus.REJECTED ? RejectionOrigin.TRADER : null);
        assertThat(audit.entries()).isEmpty();
        assertThat(outbox.row(routingId).open()).isFalse();
    }

    @Test
    void theGatewayIsCalledOutsideAnyUnitOfWork() {
        subject.attempt(order.getId(), request);

        assertThat(gateway.requests()).containsExactly(request);
        assertThat(gateway.calledInsideUnitOfWork()).isFalse();
    }

    @Test
    void theAnswerIsAppliedInOneUnitOfWork_soAFailureLeavesTheRequestToBeResent() {
        audit.failWith(new IllegalStateException("audit store down"));

        assertThatThrownBy(() -> subject.attempt(order.getId(), request)).hasMessage("audit store down");

        assertUntouchedAndOpen();
    }

    @Test
    void anAnswerForAnOrderThatIsNotStored_isAnError_andLeavesTheRequestOpen() {
        orders.remove(order.getId());

        assertThatThrownBy(() -> subject.attempt(order.getId(), request))
                .isInstanceOf(OrderNotFoundException.class);

        assertThat(outbox.row(routingId).open()).isTrue();
    }

    private void assertUntouchedAndOpen() {
        assertThat(orders.only().getStatus()).isEqualTo(OrderStatus.RECEIVED);
        assertThat(audit.entries()).isEmpty();
        assertThat(outbox.row(routingId).open()).isTrue();
    }

    private void legBMoves(OrderStatus target) {
        MoneyMarketOrder stored = orders.only();
        stored.markRouted(routingId, NOW);
        switch (target) {
            case EXECUTED ->
                    stored.propagateExecutionFromHub(
                            new ExecutionDetails(
                                    new BigDecimal("3.5"),
                                    "BNP",
                                    "BNP",
                                    NOW,
                                    new DealingReference("DL-1"),
                                    new ContractNumber("CT-HUB-1")),
                            "BNP via LOC",
                            new ContractNumber("CT-CLIENT-1"),
                            NOW);
            case CANCELLED -> stored.propagateCancelFromHub(NOW);
            case REJECTED -> stored.propagateRejectFromHub("Rejected by the trader", NOW);
            default -> {
                // ROUTED: nothing beyond the accept
            }
        }
        orders.save(stored);
    }

    private static MoneyMarketOrder clientOrder() {
        return MoneyMarketOrder.create(
                new ExternalOrderReference("CGD-PM-1"),
                CGD,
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
                "HVL-01",
                "HSBC via LOC",
                TODAY);
    }

    private static RemoteRoutingRequest requestFor(RoutingId routingId) {
        return new RemoteRoutingRequest(
                CGD,
                routingId,
                new PortfolioNumber("LOC-EUR-001"),
                "HSBC",
                new ExternalOrderReference("CGD-PM-1"),
                "EUR",
                new BigDecimal("1000000.00"),
                TODAY.plusDays(5),
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                Tenor._3M,
                null,
                new BigDecimal("3.25"),
                null,
                "CGD-HSBC-T");
    }
}
