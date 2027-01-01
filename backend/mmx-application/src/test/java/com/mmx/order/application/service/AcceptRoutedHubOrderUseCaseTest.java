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
import com.mmx.order.domain.exception.CrossOrgMembershipException;
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.CounterpartyAccounts;
import com.mmx.order.domain.model.DelegatedInstitutionGrant;
import com.mmx.order.domain.model.DelegatedGrantKey;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.Institution;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.NoticePeriod;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Hub-deployment (LODH) leg-A inbound: {@code AcceptRoutedHubOrderUseCase} validates the originating
 * client's grant against the hub's own reference data (Subscription/Increase only), requires the hub
 * institution's counterparty account for the OrderType (every operation), creates the hub-side order
 * carrying the client counterparty account on success, and emits a leg-B {@code ACCEPTED} outbox row in
 * the same transaction; a violation rejects, creating no order and emitting no event.
 *
 * <p>Spec: {@code order-routing} — remote routed order intake at the hub.
 */
@Tag("fast")
@ExtendWith(MockitoExtension.class)
class AcceptRoutedHubOrderUseCaseTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-05-01T12:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
    private static final LegalEntityCode HUB_LE = new LegalEntityCode("LOC");
    private static final LegalEntityCode CLIENT_LE = new LegalEntityCode("CGD");
    private static final String INSTITUTION_CODE = "HSBC-01";
    private static final String INSTITUTION_DISPLAY = "BankCo International";
    private static final String CURRENCY = "EUR";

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

    @Test
    void validTermOrder_withActiveGrantAndEnabledTenor_isAccepted_createsHubOrderAndSchedulesAccepted() {
        stubInstitution();
        stubGrant(
                new DelegatedInstitutionGrant(
                        INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(Tenor._3M), Set.of(), true));
        when(orderRepository.save(any())).then(returnsFirstArg());
        when(clock.today()).thenReturn(TODAY);
        when(clock.now()).thenReturn(FIXED_NOW);

        RemoteRoutingRequest request = termRequest(Tenor._3M);

        RemoteRoutingResponse response = subject.accept(request, CLIENT_LE);

        assertThat(response.isAccepted()).isTrue();
        assertThat(((RemoteRoutingResponse.Accept) response).acceptedAt()).isEqualTo(FIXED_NOW);
        verify(orderRepository).save(any());
        verify(routingOutcomeOutbox).scheduleAccepted(any(), eq(FIXED_NOW));
    }

    @Test
    void validOnCallOrder_withEnabledNotice_isAccepted() {
        stubInstitution();
        stubGrant(
                new DelegatedInstitutionGrant(
                        INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(), Set.of(NoticePeriod._24H), true));
        when(orderRepository.save(any())).then(returnsFirstArg());
        when(clock.today()).thenReturn(TODAY);
        when(clock.now()).thenReturn(FIXED_NOW);

        RemoteRoutingResponse response = subject.accept(onCallRequest(NoticePeriod._24H), CLIENT_LE);

        assertThat(response.isAccepted()).isTrue();
        verify(orderRepository).save(any());
        verify(routingOutcomeOutbox).scheduleAccepted(any(), eq(FIXED_NOW));
    }

    @Test
    void grantMissing_isRejected_noOrderNoEvent() {
        stubInstitution();
        when(delegatedGrantRepository.findByKey(grantKey())).thenReturn(Optional.empty());

        RemoteRoutingResponse response = subject.accept(termRequest(Tenor._3M), CLIENT_LE);

        assertThat(response.asReject().reason()).startsWith("Delegated grant validation failed");
        assertThat(decisions.recorded()).containsExactly(response);
        verify(orderRepository, never()).save(any());
        verify(routingOutcomeOutbox, never()).scheduleAccepted(any(), any());
    }

    @Test
    void grantInactive_isRejected() {
        stubInstitution();
        stubGrant(
                new DelegatedInstitutionGrant(
                        INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(Tenor._3M), Set.of(), false));

        RemoteRoutingResponse response = subject.accept(termRequest(Tenor._3M), CLIENT_LE);

        assertThat(response.isRejected()).isTrue();
        verify(orderRepository, never()).save(any());
        verify(routingOutcomeOutbox, never()).scheduleAccepted(any(), any());
    }

    @Test
    void termTenorNotInEnabledSet_isRejected() {
        stubInstitution();
        stubGrant(
                new DelegatedInstitutionGrant(
                        INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(Tenor._1M), Set.of(), true));

        RemoteRoutingResponse response = subject.accept(termRequest(Tenor._3M), CLIENT_LE);

        assertThat(response.isRejected()).isTrue();
        verify(orderRepository, never()).save(any());
        verify(routingOutcomeOutbox, never()).scheduleAccepted(any(), any());
    }

    @Test
    void onCallNoticeNotInEnabledSet_isRejected() {
        stubInstitution();
        stubGrant(
                new DelegatedInstitutionGrant(
                        INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(), Set.of(NoticePeriod._24H), true));

        RemoteRoutingResponse response = subject.accept(onCallRequest(NoticePeriod._48H), CLIENT_LE);

        assertThat(response.isRejected()).isTrue();
        verify(orderRepository, never()).save(any());
        verify(routingOutcomeOutbox, never()).scheduleAccepted(any(), any());
    }

    @Test
    void provenNonMember_throwsMembershipException_defenseInDepth() {
        when(membershipPort.isRemoteTradingClientOfThisHub(CLIENT_LE)).thenReturn(false);

        assertThatThrownBy(() -> subject.accept(termRequest(Tenor._3M), CLIENT_LE))
                .isInstanceOf(CrossOrgMembershipException.class);

        assertThat(decisions.recorded()).isEmpty();
        verify(orderRepository, never()).save(any());
        verify(routingOutcomeOutbox, never()).scheduleAccepted(any(), any());
    }

    @Test
    void redemptionOnARevokedGrant_isAccepted() {
        stubInstitution();
        stubGrant(new DelegatedInstitutionGrant(
                INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(), Set.of(NoticePeriod._48H), false));
        when(orderRepository.save(any())).then(returnsFirstArg());
        when(clock.today()).thenReturn(TODAY);
        when(clock.now()).thenReturn(FIXED_NOW);

        RemoteRoutingResponse response = subject.accept(onCallRequest(NoticePeriod._24H, OrderOperation.REDEMPTION), CLIENT_LE);

        assertThat(response.isAccepted()).isTrue();
        verify(routingOutcomeOutbox).scheduleAccepted(any(), eq(FIXED_NOW));
    }

    @Test
    void redemptionOnAnInstitutionNeverGrantedToTheClient_isRejected() {
        stubInstitution();
        when(delegatedGrantRepository.findByKey(grantKey())).thenReturn(Optional.empty());

        RemoteRoutingResponse response = subject.accept(onCallRequest(NoticePeriod._24H, OrderOperation.REDEMPTION), CLIENT_LE);

        assertThat(response.isRejected()).isTrue();
        verify(orderRepository, never()).save(any());
    }

    @Test
    void anInstitutionThatIsNotOneOfTheHubsOwnNativeInstitutions_isRejected() {
        stubInstitution(Institution.onboardFromGrant(
                INSTITUTION_CODE,
                "HSBC",
                new com.mmx.order.domain.model.HubInstitutionLink(HUB_LE, "HSBC"),
                new LegalEntityCode("PAR"),
                CounterpartyAccounts.of("PAR-HSBC-T", "PAR-HSBC-OC")));

        RemoteRoutingResponse response = subject.accept(onCallRequest(NoticePeriod._24H, OrderOperation.REDEMPTION), CLIENT_LE);

        assertThat(response.isRejected()).isTrue();
        assertThat(((RemoteRoutingResponse.Reject) response).reason()).contains("Unknown institution");
        assertThat(decisions.recorded()).containsExactly(response);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void decreaseOnADeactivatedHubInstitution_isAccepted() {
        stubInstitution(hubInstitution(false, CounterpartyAccounts.of("LOC-HSBC-T", "LOC-HSBC-OC")));
        stubGrant(new DelegatedInstitutionGrant(
                INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(), Set.of(NoticePeriod._24H), true));
        when(orderRepository.save(any())).then(returnsFirstArg());
        when(clock.today()).thenReturn(TODAY);
        when(clock.now()).thenReturn(FIXED_NOW);

        assertThat(subject.accept(onCallRequest(NoticePeriod._24H, OrderOperation.DECREASE), CLIENT_LE).isAccepted())
                .isTrue();
    }

    @Test
    void subscriptionOnADeactivatedHubInstitution_isRejected() {
        stubInstitution(hubInstitution(false, CounterpartyAccounts.of("LOC-HSBC-T", "LOC-HSBC-OC")));

        RemoteRoutingResponse response = subject.accept(termRequest(Tenor._3M), CLIENT_LE);

        assertThat(response.isRejected()).isTrue();
        assertThat(((RemoteRoutingResponse.Reject) response).reason()).contains("closed to new business");
        assertThat(decisions.recorded()).containsExactly(response);
        verify(orderRepository, never()).save(any());
        verify(routingOutcomeOutbox, never()).scheduleAccepted(any(), any());
    }

    @Test
    void missingHubCounterpartyAccount_isRejected_forEveryOperation() {
        stubInstitution(hubInstitution(true, CounterpartyAccounts.of("LOC-HSBC-T", null)));

        RemoteRoutingResponse response = subject.accept(onCallRequest(NoticePeriod._24H, OrderOperation.REDEMPTION), CLIENT_LE);

        assertThat(response.isRejected()).isTrue();
        assertThat(((RemoteRoutingResponse.Reject) response).reason()).contains("OnCall counterparty account");
        assertThat(decisions.recorded()).containsExactly(response);
        verify(orderRepository, never()).save(any());
        verify(routingOutcomeOutbox, never()).scheduleAccepted(any(), any());
    }

    @Test
    void acceptedHubSideOrder_storesTheClientCounterpartyAccount() {
        stubInstitution();
        stubGrant(
                new DelegatedInstitutionGrant(
                        INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(Tenor._3M), Set.of(), true));
        when(orderRepository.save(any())).then(returnsFirstArg());
        when(clock.today()).thenReturn(TODAY);
        when(clock.now()).thenReturn(FIXED_NOW);

        subject.accept(termRequest(Tenor._3M), CLIENT_LE);

        ArgumentCaptor<MoneyMarketOrder> captor = ArgumentCaptor.forClass(MoneyMarketOrder.class);
        verify(orderRepository).save(captor.capture());
        assertThat(captor.getValue().getClientCounterpartyAccount()).isEqualTo("CGD-CLIENT-ACC");
        assertThat(captor.getValue().getCounterparty()).isEqualTo(INSTITUTION_DISPLAY);
    }

    @Test
    void anAcceptIsRecordedBeforeTheOrderIsSaved() {
        stubInstitution();
        stubGrant(
                new DelegatedInstitutionGrant(
                        INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(Tenor._3M), Set.of(), true));
        List<RemoteRoutingResponse> recordedAtSave = new ArrayList<>();
        when(orderRepository.save(any())).then(invocation -> {
            recordedAtSave.addAll(decisions.recorded());
            return invocation.getArgument(0);
        });

        RemoteRoutingResponse response = subject.accept(termRequest(Tenor._3M), CLIENT_LE);

        assertThat(recordedAtSave).containsExactly(response);
    }

    @Test
    void aValueDateOfYesterday_isRefused_namingTheDate_andRecorded() {
        lenientStubAcceptableTermRequest();

        RemoteRoutingResponse response = subject.accept(withValueDate(termRequest(Tenor._3M), TODAY.minusDays(1)), CLIENT_LE);

        assertThat(response).isEqualTo(new RemoteRoutingResponse.Reject("Value date 2026-04-30 has passed"));
        assertThat(decisions.recorded()).containsExactly(response);
        verify(orderRepository, never()).save(any());
        verify(routingOutcomeOutbox, never()).scheduleAccepted(any(), any());
    }

    @Test
    void aValueDateOfToday_isAccepted() {
        lenientStubAcceptableTermRequest();
        when(orderRepository.save(any())).then(returnsFirstArg());

        RemoteRoutingResponse response = subject.accept(withValueDate(termRequest(Tenor._3M), TODAY), CLIENT_LE);

        assertThat(response.isAccepted()).isTrue();
        verify(orderRepository).save(any());
    }

    @Test
    void aRedemptionWithAPassedValueDate_isRefused() {
        lenient().when(institutionRepository.findByInstitutionCode(INSTITUTION_CODE))
                .thenReturn(Optional.of(hubInstitution(true, CounterpartyAccounts.of("LOC-HSBC-T", "LOC-HSBC-OC"))));
        lenient().when(delegatedGrantRepository.findByKey(grantKey()))
                .thenReturn(Optional.of(new DelegatedInstitutionGrant(
                        INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(), Set.of(NoticePeriod._24H), true)));
        lenient().when(orderRepository.save(any())).then(returnsFirstArg());

        RemoteRoutingResponse response = subject.accept(
                withValueDate(onCallRequest(NoticePeriod._24H, OrderOperation.REDEMPTION), TODAY.minusDays(1)),
                CLIENT_LE);

        assertThat(response.isRejected()).isTrue();
        verify(orderRepository, never()).save(any());
    }

    /** Lenient: a request refused for its value date needs neither the institution nor the grant. */
    private void lenientStubAcceptableTermRequest() {
        lenient().when(institutionRepository.findByInstitutionCode(INSTITUTION_CODE))
                .thenReturn(Optional.of(hubInstitution(true, CounterpartyAccounts.of("LOC-HSBC-T", "LOC-HSBC-OC"))));
        lenient().when(delegatedGrantRepository.findByKey(grantKey()))
                .thenReturn(Optional.of(new DelegatedInstitutionGrant(
                        INSTITUTION_CODE, CLIENT_LE, CURRENCY, Set.of(Tenor._3M), Set.of(), true)));
    }

    private static RemoteRoutingRequest withValueDate(RemoteRoutingRequest r, LocalDate valueDate) {
        return new RemoteRoutingRequest(
                r.originatingLegalEntityCode(), r.routingId(), r.portfolioNumber(), r.institutionCode(),
                r.originatingExternalOrderReference(), r.currency(), r.amount(), valueDate, r.orderType(),
                r.orderOperation(), r.tenor(), r.noticePeriod(), r.minimumRate(), r.sourceContractNumber(),
                r.clientCounterpartyAccount());
    }

    private void stubInstitution() {
        stubInstitution(hubInstitution(true, CounterpartyAccounts.of("LOC-HSBC-T", "LOC-HSBC-OC")));
    }

    private void stubInstitution(Institution institution) {
        when(institutionRepository.findByInstitutionCode(INSTITUTION_CODE)).thenReturn(Optional.of(institution));
    }

    private static Institution hubInstitution(boolean active, CounterpartyAccounts accounts) {
        return new Institution(INSTITUTION_CODE, INSTITUTION_DISPLAY, HUB_LE, null, accounts, active, 1);
    }

    private void stubGrant(DelegatedInstitutionGrant grant) {
        when(delegatedGrantRepository.findByKey(grantKey())).thenReturn(Optional.of(grant));
    }

    private DelegatedGrantKey grantKey() {
        return new DelegatedGrantKey(INSTITUTION_CODE, CLIENT_LE, CURRENCY);
    }

    private static RemoteRoutingRequest termRequest(Tenor tenor) {
        return new RemoteRoutingRequest(
                CLIENT_LE,
                RoutingId.fromClientOrderId(UUID.randomUUID()),
                new PortfolioNumber("LOC-EUR-001"),
                INSTITUTION_CODE,
                new ExternalOrderReference("CGD-PM-1"),
                CURRENCY,
                new BigDecimal("1000000.00"),
                TODAY.plusDays(5),
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                tenor,
                null,
                new BigDecimal("3.25"),
                null,
                "CGD-CLIENT-ACC");
    }

    private static RemoteRoutingRequest onCallRequest(NoticePeriod noticePeriod) {
        return onCallRequest(noticePeriod, OrderOperation.SUBSCRIPTION);
    }

    private static RemoteRoutingRequest onCallRequest(NoticePeriod noticePeriod, OrderOperation operation) {
        return new RemoteRoutingRequest(
                CLIENT_LE,
                RoutingId.fromClientOrderId(UUID.randomUUID()),
                new PortfolioNumber("LOC-EUR-001"),
                INSTITUTION_CODE,
                new ExternalOrderReference("CGD-PM-2"),
                CURRENCY,
                new BigDecimal("1000000.00"),
                TODAY.plusDays(1),
                OrderType.ON_CALL,
                operation,
                null,
                noticePeriod,
                null,
                operation == OrderOperation.SUBSCRIPTION ? null : new ContractNumber("CT-00042"),
                "CGD-CLIENT-ACC");
    }
}
