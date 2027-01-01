package com.mmx.order.application.service;

import com.mmx.order.application.command.ReceiveOrderCommand;
import com.mmx.order.application.port.in.RemoteOrderOutcome;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.OperationalSignalPort;
import com.mmx.order.application.port.out.RemoteRoutingCircuitOpenException;
import com.mmx.order.application.port.out.RemoteRoutingCircuitPolicy;
import com.mmx.order.application.port.out.RemoteRoutingGateway;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RemoteRoutingTransientFailureException;
import com.mmx.order.application.support.FakeRemoteRoutingGateway;
import com.mmx.order.application.support.InMemoryClientEnablementRepository;
import com.mmx.order.application.support.InMemoryInstitutionRepository;
import com.mmx.order.application.support.InMemoryLegARequestOutbox;
import com.mmx.order.application.support.InMemoryOrderRepository;
import com.mmx.order.application.support.InMemoryUnitOfWork;
import com.mmx.order.application.support.RecordingAuditLogger;
import com.mmx.order.domain.exception.OrderNotFoundException;
import com.mmx.order.domain.model.ClientEnablement;
import com.mmx.order.domain.model.CounterpartyAccounts;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.HubInstitutionLink;
import com.mmx.order.domain.model.Institution;
import com.mmx.order.domain.model.LegalEntity;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RejectionOrigin;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Resending unanswered Leg A requests. Orders enter through the real remote intake with a silent hub.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order; remote account
 * resolution via ExternalIdentityGateway (resolved once, at intake).
 */
@Tag("fast")
class ResendLegAServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
    private static final LegalEntityCode CGD = new LegalEntityCode("CGD");
    private static final LegalEntityCode LOC = new LegalEntityCode("LOC");

    private static final Duration RECOVERY = Duration.ofSeconds(30);

    private final MovableClock clock = new MovableClock(Instant.parse("2026-05-01T12:00:00Z"));
    private final InMemoryUnitOfWork unitOfWork = new InMemoryUnitOfWork();
    private final InMemoryOrderRepository orders = new InMemoryOrderRepository(unitOfWork);
    private final InMemoryLegARequestOutbox outbox = new InMemoryLegARequestOutbox(unitOfWork);
    private final RecordingAuditLogger audit = new RecordingAuditLogger(unitOfWork);
    private final FakeRemoteRoutingGateway gateway = new FakeRemoteRoutingGateway(unitOfWork);
    private final LegAHandshake handshake = new LegAHandshake(gateway, orders, outbox, unitOfWork, audit, clock);
    private final ResendLegAService subject = new ResendLegAService(outbox, orders, handshake, unitOfWork, clock);

    private int accountResolutions;

    @Test
    void aDueRequestIsSentWithItsStoredContent_withoutResolvingTheAccountAgain() {
        UUID orderId = submitToASilentHub("CGD-PM-1");
        RemoteRoutingRequest first = gateway.requests().getFirst();
        timeForTheNextAttempt();
        accept();

        subject.resendDue(20);

        assertThat(gateway.requests()).containsExactly(first, first);
        assertThat(accountResolutions).isEqualTo(1);
        assertThat(order(orderId).getStatus()).isEqualTo(OrderStatus.ROUTED);
        assertThat(outbox.row(first.routingId()).open()).isFalse();
        assertThat(audit.entries())
                .containsExactly(new RecordingAuditLogger.Entry(orderId, "ORDER_ROUTED", "PORTFOLIO_MANAGEMENT"));
    }

    @Test
    void aRequestThatIsNotDueYetIsNotSent() {
        submitToASilentHub("CGD-PM-1");

        subject.resendDue(20);

        assertThat(gateway.requests()).hasSize(1);
    }

    @Test
    void theClaimIsCommittedBeforeTheSend_whichRunsOutsideAnyUnitOfWork() {
        submitToASilentHub("CGD-PM-1");
        RoutingId routingId = gateway.requests().getFirst().routingId();
        timeForTheNextAttempt();
        gateway.behaveAs(sent -> {
            throw new Error("process died during the resend");
        });

        assertThatThrownBy(() -> subject.resendDue(20)).hasMessage("process died during the resend");

        assertThat(outbox.row(routingId).attempts()).isEqualTo(2);
        assertThat(gateway.calledInsideUnitOfWork()).isFalse();
    }

    @Test
    void anOrderNoLongerReceivedHasItsRequestClosed_andNothingIsSent() {
        UUID orderId = submitToASilentHub("CGD-PM-1");
        RoutingId routingId = gateway.requests().getFirst().routingId();
        MoneyMarketOrder movedByLegB = order(orderId);
        movedByLegB.markRouted(routingId, clock.now());
        orders.save(movedByLegB);
        timeForTheNextAttempt();

        subject.resendDue(20);

        assertThat(gateway.requests()).hasSize(1);
        assertThat(outbox.row(routingId).open()).isFalse();
        assertThat(order(orderId).getStatus()).isEqualTo(OrderStatus.ROUTED);
        assertThat(audit.entries()).isEmpty();
    }

    @Test
    void aClosedRequestDoesNotStopTheRestOfTheBatch() {
        UUID closedByLegB = submitToASilentHub("CGD-PM-1");
        UUID waiting = submitToASilentHub("CGD-PM-2");
        MoneyMarketOrder movedByLegB = order(closedByLegB);
        movedByLegB.markRouted(movedByLegB.getRoutingId(), clock.now());
        orders.save(movedByLegB);
        timeForTheNextAttempt();
        accept();

        subject.resendDue(20);

        assertThat(order(waiting).getStatus()).isEqualTo(OrderStatus.ROUTED);
    }

    @Test
    void aRefusalOnAResendRejectsTheOrder() {
        UUID orderId = submitToASilentHub("CGD-PM-1");
        timeForTheNextAttempt();
        gateway.answer(new RemoteRoutingResponse.Reject("Delegated grant validation failed"));

        subject.resendDue(20);

        assertThat(order(orderId).getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(order(orderId).getRejectionReason()).isEqualTo("Delegated grant validation failed");
        assertThat(order(orderId).getRejectionOrigin()).isEqualTo(RejectionOrigin.ROUTING_FAILURE);
        assertThat(audit.entries())
                .containsExactly(new RecordingAuditLogger.Entry(
                        orderId, "ORDER_ROUTING_REJECTED", "PORTFOLIO_MANAGEMENT"));
    }

    @Test
    void anUnansweredRequestDoesNotStopTheNextOne() {
        UUID unanswerable = submitToASilentHub("CGD-PM-1");
        UUID waiting = submitToASilentHub("CGD-PM-2");
        timeForTheNextAttempt();
        gateway.behaveAs(sent -> {
            if (sent.originatingExternalOrderReference().value().equals("CGD-PM-1")) {
                throw new RemoteRoutingTransientFailureException("HTTP 400");
            }
            return new RemoteRoutingResponse.Accept(clock.now());
        });

        subject.resendDue(20);

        assertThat(order(unanswerable).getStatus()).isEqualTo(OrderStatus.RECEIVED);
        assertThat(order(waiting).getStatus()).isEqualTo(OrderStatus.ROUTED);
    }

    @Test
    void anOpenCircuitEndsTheBatch() {
        submitToASilentHub("CGD-PM-1");
        submitToASilentHub("CGD-PM-2");
        timeForTheNextAttempt();
        gateway.fail(new RemoteRoutingCircuitOpenException("circuit open"));

        subject.resendDue(20);

        assertThat(gateway.requests()).hasSize(3);
        assertThat(outbox.rows().values()).extracting(InMemoryLegARequestOutbox.Row::attempts)
                .containsExactly(1, 1);
    }

    /** Shipped settings: the fake outbox backs off 60s, the circuit opens at 5 and recovers after 30s. */
    @Test
    void anOrderThatKeepsGettingNoAnswer_doesNotStarveAnotherThroughTheCircuit() {
        UUID unanswerable = submitToASilentHub("CGD-PM-1");
        UUID waiting = submitToASilentHub("CGD-PM-2");
        List<Instant> openings = new ArrayList<>();
        ResendLegAService relay = relayThroughTheCircuit(openings);
        for (int second = 0; openings.isEmpty(); second++) {
            assertThat(second).as("seconds of outage before the circuit opens").isLessThan(600);
            tickAfterASecond(relay);
        }
        gateway.behaveAs(sent -> {
            if (sent.originatingExternalOrderReference().value().equals("CGD-PM-1")) {
                throw new RemoteRoutingTransientFailureException("HTTP 500");
            }
            return new RemoteRoutingResponse.Accept(clock.now());
        });

        // One recovery period and one maximum backoff are more than enough.
        for (int second = 0; second < 90; second++) {
            tickAfterASecond(relay);
        }

        assertThat(order(waiting).getStatus()).isEqualTo(OrderStatus.ROUTED);
        assertThat(order(unanswerable).getStatus()).isEqualTo(OrderStatus.RECEIVED);
    }

    @Test
    void aRequestTheCircuitRefusesKeepsItsDueTimeAndAttemptCount() {
        submitToASilentHub("CGD-PM-1");
        RoutingId routingId = gateway.requests().getFirst().routingId();
        timeForTheNextAttempt();
        InMemoryLegARequestOutbox.Row before = outbox.row(routingId);
        gateway.fail(new RemoteRoutingCircuitOpenException("circuit open"));

        subject.resendDue(20);

        assertThat(outbox.row(routingId)).isEqualTo(before);
    }

    @Test
    void theRequestThatTripsTheCircuitWasSent_soItKeepsItsBackoff() {
        submitToASilentHub("CGD-PM-1");
        RoutingId routingId = gateway.requests().getFirst().routingId();
        timeForTheNextAttempt();
        ResilientRemoteRoutingGateway circuit = new ResilientRemoteRoutingGateway(
                gateway, clock, onCircuitOpen(openedAt -> {}), new RemoteRoutingCircuitPolicy(1, RECOVERY));
        relay(circuit).resendDue(20);

        assertThat(gateway.requests()).hasSize(2);
        assertThat(outbox.row(routingId).attempts()).isEqualTo(2);
        assertThat(outbox.row(routingId).nextAttemptAt()).isEqualTo(clock.now().plus(Duration.ofMinutes(1)));
    }

    @Test
    void theBatchSizeIsRespected() {
        submitToASilentHub("CGD-PM-1");
        submitToASilentHub("CGD-PM-2");
        submitToASilentHub("CGD-PM-3");
        timeForTheNextAttempt();
        accept();

        subject.resendDue(2);

        assertThat(gateway.requests()).hasSize(5);
        assertThat(orders.all()).extracting(MoneyMarketOrder::getStatus)
                .containsExactlyInAnyOrder(OrderStatus.ROUTED, OrderStatus.ROUTED, OrderStatus.RECEIVED);
    }

    @Test
    void manyUnansweredRoundsFollowedByAnAccept_giveRouted() {
        UUID orderId = submitToASilentHub("CGD-PM-1");
        for (int round = 0; round < 50; round++) {
            timeForTheNextAttempt();
            subject.resendDue(20);
        }
        assertThat(order(orderId).getStatus()).isEqualTo(OrderStatus.RECEIVED);
        assertThat(gateway.requests()).hasSize(51);
        timeForTheNextAttempt();
        accept();

        subject.resendDue(20);

        assertThat(order(orderId).getStatus()).isEqualTo(OrderStatus.ROUTED);
    }

    @Test
    void aStoredRequestWhoseOrderIsMissing_isAnErrorAndIsNotSent() {
        UUID orderId = submitToASilentHub("CGD-PM-1");
        orders.remove(orderId);
        timeForTheNextAttempt();

        assertThatThrownBy(() -> subject.resendDue(20)).isInstanceOf(OrderNotFoundException.class);

        assertThat(gateway.requests()).hasSize(1);
    }

    private UUID submitToASilentHub(String externalReference) {
        gateway.fail(new RemoteRoutingTransientFailureException("no answer"));
        InMemoryInstitutionRepository institutions = new InMemoryInstitutionRepository();
        institutions.put(Institution.onboardFromGrant(
                "HVL-01",
                "HSBC",
                new HubInstitutionLink(LOC, "HSBC"),
                CGD,
                CounterpartyAccounts.of("CGD-HSBC-T", "CGD-HSBC-OC")));
        InMemoryClientEnablementRepository enablement = new InMemoryClientEnablementRepository();
        enablement.save(CGD, new ClientEnablement("HVL-01", "EUR", Set.of(Tenor._3M), Set.of()));
        RemoteRoutedOrderIntake intake =
                new RemoteRoutedOrderIntake(
                        (client, portfolio, hub) -> {
                            accountResolutions++;
                            return Optional.of(new PortfolioNumber("LOC-EUR-001"));
                        },
                        institutions,
                        enablement,
                        orders,
                        outbox,
                        handshake,
                        unitOfWork,
                        audit,
                        clock);
        LegalEntity client = LegalEntity.tradingClient(
                CGD, new OrganisationCode("CGEG"), LegalEntity.tradingHub(LOC, new OrganisationCode("LODH")));
        return intake.completeIntake(
                        new ReceiveOrderCommand(
                                new ExternalOrderReference(externalReference),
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
                                "HVL-01"),
                        client)
                .orderId();
    }

    private ResendLegAService relayThroughTheCircuit(List<Instant> openings) {
        return relay(new ResilientRemoteRoutingGateway(
                gateway,
                clock,
                onCircuitOpen(openings::add),
                new RemoteRoutingCircuitPolicy(5, RECOVERY)));
    }

    private static OperationalSignalPort onCircuitOpen(Consumer<Instant> opened) {
        return new OperationalSignalPort() {
            @Override
            public void emitRemoteRoutingCircuitOpen(
                    RemoteRoutingRequest request, int consecutiveFailures, Instant openedAt) {
                opened.accept(openedAt);
            }

            @Override
            public void emitAcceptedForRefusedOrder(RemoteOrderOutcome.Accepted outcome) {
                throw new AssertionError("no leg-B outcome is expected here");
            }
        };
    }

    private ResendLegAService relay(RemoteRoutingGateway circuit) {
        LegAHandshake throughTheCircuit = new LegAHandshake(circuit, orders, outbox, unitOfWork, audit, clock);
        return new ResendLegAService(outbox, orders, throughTheCircuit, unitOfWork, clock);
    }

    private void tickAfterASecond(ResendLegAService relay) {
        clock.advance(Duration.ofSeconds(1));
        relay.resendDue(20);
    }

    private void accept() {
        gateway.answer(new RemoteRoutingResponse.Accept(clock.now()));
    }

    /** Past every backoff of the fake outbox. */
    private void timeForTheNextAttempt() {
        clock.advance(Duration.ofMinutes(2));
    }

    private MoneyMarketOrder order(UUID id) {
        return orders.findById(id).orElseThrow();
    }

    private static final class MovableClock implements Clock {
        private Instant now;

        private MovableClock(Instant start) {
            now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant now() {
            return now;
        }

        @Override
        public LocalDate today() {
            return TODAY;
        }
    }
}
