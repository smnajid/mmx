package com.mmx.order.application.service;

import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.CrossOrgMembershipPort;
import com.mmx.order.application.port.out.DelegatedGrantRepository;
import com.mmx.order.application.port.out.InstitutionRepository;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RoutingOutcomeOutbox;
import com.mmx.order.application.support.InMemoryRoutedOrderDecisions;
import com.mmx.order.domain.exception.DuplicateRoutedHubOrderException;
import com.mmx.order.domain.model.DelegatedInstitutionGrant;
import com.mmx.order.domain.model.DelegatedGrantKey;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.CounterpartyAccounts;
import com.mmx.order.domain.model.Institution;
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.DealingReference;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.TraderId;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Cross-boundary idempotency for leg-A: a repeat of an accepted request is answered from a read of the persisted
 * order; every other request for the same {@code (originatingLegalEntityCode, routingId)} gets the one standing
 * decision, and only the request that records an accept creates the order and its {@code ACCEPTED} outbox row.
 *
 * <p>Spec: {@code order-routing} — the hub keeps one decision per routed order.
 */
@Tag("fast")
@ExtendWith(MockitoExtension.class)
class AcceptRoutedHubOrderIdempotencyTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-05-01T12:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
    private static final LegalEntityCode HUB_LE = new LegalEntityCode("LOC");
    private static final LegalEntityCode CLIENT_LE = new LegalEntityCode("CGD");
    private static final String INSTITUTION_CODE = "HSBC-01";
    private static final String CURRENCY = "EUR";
    private static final RoutingId ROUTING_ID = RoutingId.fromClientOrderId(UUID.randomUUID());

    @Mock
    CrossOrgMembershipPort membershipPort;
    @Mock
    DelegatedGrantRepository delegatedGrantRepository;
    @Mock
    InstitutionRepository institutionRepository;
    @Mock
    OrderRepository orderRepository;
    @Mock
    RoutingOutcomeOutbox routingOutcomeOutbox;
    @Mock
    Clock clock;

    private final InMemoryRoutedOrderDecisions decisions = new InMemoryRoutedOrderDecisions();

    AcceptRoutedHubOrderService subject;

    @BeforeEach
    void setUp() {
        subject =
                new AcceptRoutedHubOrderService(
                        HUB_LE,
                        membershipPort,
                        delegatedGrantRepository,
                        institutionRepository,
                        orderRepository,
                        decisions,
                        routingOutcomeOutbox,
                        clock);
        lenient().when(membershipPort.isRemoteTradingClientOfThisHub(CLIENT_LE)).thenReturn(true);
        lenient().when(clock.today()).thenReturn(TODAY);
        lenient().when(clock.now()).thenReturn(FIXED_NOW);
    }

    /** The unique index is a last safeguard: a violation gets no answer, so the client deployment resends. */
    @Test
    void aCollisionOnSave_reachesTheCaller() {
        stubAcceptableRequest();
        DuplicateRoutedHubOrderException collision = new DuplicateRoutedHubOrderException("collision");
        when(orderRepository.save(any())).thenThrow(collision);
        when(orderRepository.findHubOrderByOriginatingAndRoutingId(CLIENT_LE, ROUTING_ID))
                .thenReturn(Optional.empty(), Optional.of(hubOrder()));

        assertThatThrownBy(() -> subject.accept(termRequest(), CLIENT_LE)).isSameAs(collision);
    }

    @Test
    void aRefusedRequestThatWouldNowBeAccepted_getsTheOriginalRefusal() {
        stubInstitution();
        when(delegatedGrantRepository.findByKey(new DelegatedGrantKey(INSTITUTION_CODE, CLIENT_LE, CURRENCY)))
                .thenReturn(Optional.empty(), Optional.of(grantFor(CLIENT_LE)));

        RemoteRoutingResponse first = subject.accept(termRequest(), CLIENT_LE);
        RemoteRoutingResponse repeat = subject.accept(termRequest(), CLIENT_LE);

        assertThat(first.isRejected()).isTrue();
        assertThat(repeat).isEqualTo(first);
        verify(orderRepository, never()).save(any());
        verifyNoInteractions(routingOutcomeOutbox);
    }

    @Test
    void anAcceptThatLostToAnAccept_answersAccept_andCreatesNothing() {
        stubAcceptableRequest();
        decide(new RemoteRoutingResponse.Accept(FIXED_NOW.minusSeconds(5)));

        RemoteRoutingResponse response = subject.accept(termRequest(), CLIENT_LE);

        assertThat(response.isAccepted()).isTrue();
        verify(orderRepository, never()).save(any());
        verifyNoInteractions(routingOutcomeOutbox);
    }

    @Test
    void anAcceptThatLostToARefusal_answersThatRefusal_andCreatesNothing() {
        stubAcceptableRequest();
        RemoteRoutingResponse standing = new RemoteRoutingResponse.Reject("Refused by the other request");
        decide(standing);

        RemoteRoutingResponse response = subject.accept(termRequest(), CLIENT_LE);

        assertThat(response).isEqualTo(standing);
        verify(orderRepository, never()).save(any());
        verifyNoInteractions(routingOutcomeOutbox);
    }

    @Test
    void aRepeatOfAnAcceptedOrder_isAcceptedAfterItsValueDate() {
        MoneyMarketOrder existing = hubOrder();
        lenient().when(clock.today()).thenReturn(TODAY.plusDays(6));
        lenient().when(clock.now()).thenReturn(existing.getCreatedAt().plus(Duration.ofDays(6)));
        when(orderRepository.findHubOrderByOriginatingAndRoutingId(CLIENT_LE, ROUTING_ID))
                .thenReturn(Optional.of(existing));

        RemoteRoutingResponse response = subject.accept(termRequest(), CLIENT_LE);

        assertThat(response).isEqualTo(new RemoteRoutingResponse.Accept(existing.getCreatedAt()));
        verify(orderRepository, never()).save(any());
        verifyNoInteractions(routingOutcomeOutbox);
    }

    @Test
    void aRepeatOfARefusal_keepsItsFirstReasonAfterTheValueDate() {
        stubInstitution();
        when(delegatedGrantRepository.findByKey(new DelegatedGrantKey(INSTITUTION_CODE, CLIENT_LE, CURRENCY)))
                .thenReturn(Optional.empty());
        RemoteRoutingResponse first = subject.accept(termRequest(), CLIENT_LE);
        lenient().when(clock.today()).thenReturn(TODAY.plusDays(6));

        RemoteRoutingResponse repeat = subject.accept(termRequest(), CLIENT_LE);

        assertThat(repeat).isEqualTo(first);
        assertThat(repeat.asReject().reason()).startsWith("Delegated grant validation failed");
    }

    @Test
    void theSameRoutingIdFromAnotherLegalEntity_isDecidedSeparately() {
        LegalEntityCode otherClient = new LegalEntityCode("PAR");
        stubInstitution();
        when(membershipPort.isRemoteTradingClientOfThisHub(otherClient)).thenReturn(true);
        when(delegatedGrantRepository.findByKey(new DelegatedGrantKey(INSTITUTION_CODE, otherClient, CURRENCY)))
                .thenReturn(Optional.of(grantFor(otherClient)));
        when(orderRepository.save(any())).then(returnsFirstArg());
        decide(new RemoteRoutingResponse.Reject("Refused for CGD"));

        RemoteRoutingResponse response = subject.accept(termRequest(), otherClient);

        assertThat(response.isAccepted()).isTrue();
        assertThat(decisions.recorded()).hasSize(2);
    }

    @Test
    void legARetry_orderAlreadyPersisted_returnsAcceptWithoutSavingOrRescheduling() {
        MoneyMarketOrder existing = hubOrder();
        when(orderRepository.findHubOrderByOriginatingAndRoutingId(CLIENT_LE, ROUTING_ID))
                .thenReturn(Optional.of(existing));

        RemoteRoutingResponse response = subject.accept(termRequest(), CLIENT_LE);

        // A flush-time unique violation would mark the caller's transaction rollback-only, so a plain retry
        // must be answered from a read, never by provoking the collision.
        assertThat(response).isEqualTo(new RemoteRoutingResponse.Accept(existing.getCreatedAt()));
        assertThat(decisions.recorded()).isEmpty();
        verify(orderRepository, never()).save(any());
        verify(routingOutcomeOutbox, never()).scheduleAccepted(any(), any());
    }

    /** A resend can arrive at any later time, after the desk is done with the hub-side order. */
    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"EXECUTED", "REJECTED"})
    void legAResend_hubOrderAlreadyTerminal_returnsTheSameAccept_andLeavesItAlone(OrderStatus terminal) {
        // The hub would still accept this request on its merits, so only the early lookup can answer it quietly.
        lenient().when(institutionRepository.findByInstitutionCode(INSTITUTION_CODE))
                .thenReturn(Optional.of(new Institution(INSTITUTION_CODE, "BankCo International", HUB_LE, null, CounterpartyAccounts.of("LOC-HSBC-T", "LOC-HSBC-OC"), true, 1)));
        lenient().when(delegatedGrantRepository.findByKey(
                        new DelegatedGrantKey(INSTITUTION_CODE, CLIENT_LE, CURRENCY)))
                .thenReturn(Optional.of(
                        new DelegatedInstitutionGrant(
                                INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(Tenor._3M), Set.of(), true)));
        MoneyMarketOrder existing = hubOrder();
        existing.assign(new TraderId("trader-1"), FIXED_NOW);
        if (terminal == OrderStatus.EXECUTED) {
            existing.execute(
                    new BigDecimal("3.50"),
                    "BankCo International",
                    INSTITUTION_CODE,
                    new DealingReference("DL-1"),
                    new ContractNumber("CT-1"),
                    new TraderId("trader-1"),
                    FIXED_NOW);
        } else {
            existing.reject(new TraderId("trader-1"), "No liquidity", FIXED_NOW);
        }
        when(orderRepository.findHubOrderByOriginatingAndRoutingId(CLIENT_LE, ROUTING_ID))
                .thenReturn(Optional.of(existing));

        RemoteRoutingResponse response = subject.accept(termRequest(), CLIENT_LE);

        assertThat(response).isEqualTo(new RemoteRoutingResponse.Accept(existing.getCreatedAt()));
        assertThat(existing.getStatus()).isEqualTo(terminal);
        verify(orderRepository, never()).save(any());
        verifyNoInteractions(routingOutcomeOutbox);
    }

    private void stubInstitution() {
        when(institutionRepository.findByInstitutionCode(INSTITUTION_CODE))
                .thenReturn(Optional.of(new Institution(INSTITUTION_CODE, "BankCo International", HUB_LE, null, CounterpartyAccounts.of("LOC-HSBC-T", "LOC-HSBC-OC"), true, 1)));
    }

    private void stubAcceptableRequest() {
        stubInstitution();
        when(delegatedGrantRepository.findByKey(new DelegatedGrantKey(INSTITUTION_CODE, CLIENT_LE, CURRENCY)))
                .thenReturn(Optional.of(grantFor(CLIENT_LE)));
    }

    private static DelegatedInstitutionGrant grantFor(LegalEntityCode client) {
        return new DelegatedInstitutionGrant(
                INSTITUTION_CODE, client, CURRENCY, Set.of(Tenor._3M), Set.of(), true);
    }

    /** Another request for this routed order committed its decision first. */
    private void decide(RemoteRoutingResponse decision) {
        decisions.recordUnlessDecided(CLIENT_LE, ROUTING_ID, decision, FIXED_NOW);
    }

    private static MoneyMarketOrder hubOrder() {
        return MoneyMarketOrder.createHubSideFromRouting(
                new com.mmx.order.domain.model.RoutedHubOrderDraft(
                        HUB_LE,
                        new PortfolioNumber("LOC-EUR-001"),
                        INSTITUTION_CODE,
                        "BankCo International",
                        CURRENCY,
                        new BigDecimal("1000000.00"),
                        TODAY.plusDays(5),
                        OrderType.TERM,
                        OrderOperation.SUBSCRIPTION,
                        Tenor._3M,
                        null,
                        new BigDecimal("3.25"),
                        null,
                        ROUTING_ID,
                        CLIENT_LE,
                        new ExternalOrderReference("CGD-PM-1")),
                TODAY);
    }

    private static RemoteRoutingRequest termRequest() {
        return new RemoteRoutingRequest(
                CLIENT_LE,
                ROUTING_ID,
                new PortfolioNumber("LOC-EUR-001"),
                INSTITUTION_CODE,
                new ExternalOrderReference("CGD-PM-1"),
                CURRENCY,
                new BigDecimal("1000000.00"),
                TODAY.plusDays(5),
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                Tenor._3M,
                null,
                new BigDecimal("3.25"),
                null,
                "CGD-CLIENT-ACC");
    }
}
