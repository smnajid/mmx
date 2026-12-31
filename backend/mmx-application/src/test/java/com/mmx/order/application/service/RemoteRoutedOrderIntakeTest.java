package com.mmx.order.application.service;

import com.mmx.order.application.command.ReceiveOrderCommand;
import com.mmx.order.application.port.in.IntakeUseCase;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.ExternalIdentityGateway;
import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.RemoteRoutingCircuitOpenException;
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
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.CounterpartyAccounts;
import com.mmx.order.domain.model.DealingReference;
import com.mmx.order.domain.model.ExecutionDetails;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.HubInstitutionLink;
import com.mmx.order.domain.model.Institution;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.LegalEntity;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.NoticePeriod;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RejectionOrigin;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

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

/**
 * Client-deployment (CGEG) leg-A outbound orchestration: {@code RemoteRoutedOrderIntake} resolves the
 * hub-side account via {@code ExternalIdentityGateway}, commits the client-side order together with the
 * {@link RemoteRoutingRequest} to send, then sends it once and applies the answer (accept → {@code ROUTED}, reject → {@code REJECTED}, silence → stays
 * {@code RECEIVED}). Spec: {@code order-routing} — Remote account resolution via
 * ExternalIdentityGateway; Silence is never terminal; Routing-failure reject is HTTP-only.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal; routing-failure reject is HTTP-only.
 */
@Tag("fast")
class RemoteRoutedOrderIntakeTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-05-01T12:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
    private static final LegalEntityCode CLIENT_LE = new LegalEntityCode("CGD");
    private static final LegalEntityCode HUB_LE = new LegalEntityCode("LOC");
    private static final OrganisationCode CLIENT_ORG = new OrganisationCode("CGEG");
    private static final OrganisationCode HUB_ORG = new OrganisationCode("LODH");
    private static final String HUB_INSTITUTION_CODE = "HSBC";
    private static final String ONBOARDED_CODE = "HVL-01";
    private static final String CURRENCY = "EUR";
    private static final PortfolioNumber CLIENT_PORTFOLIO = new PortfolioNumber("CGD-PM-77");
    private static final PortfolioNumber RESOLVED_HUB_PORTFOLIO = new PortfolioNumber("LOC-EUR-001");

    private static final Clock CLOCK = new Clock() {
        @Override
        public Instant now() {
            return FIXED_NOW;
        }

        @Override
        public LocalDate today() {
            return TODAY;
        }
    };

    private final InMemoryUnitOfWork unitOfWork = new InMemoryUnitOfWork();
    private final InMemoryOrderRepository orders = new InMemoryOrderRepository(unitOfWork);
    private final InMemoryLegARequestOutbox outbox = new InMemoryLegARequestOutbox(unitOfWork);
    private final RecordingAuditLogger audit = new RecordingAuditLogger(unitOfWork);
    private final FakeRemoteRoutingGateway gateway = new FakeRemoteRoutingGateway(unitOfWork);

    private Optional<PortfolioNumber> resolvedAccount = Optional.of(RESOLVED_HUB_PORTFOLIO);
    private final List<Boolean> accountResolutionsInsideUnitOfWork = new ArrayList<>();

    InMemoryInstitutionRepository institutionRepository;
    InMemoryClientEnablementRepository clientEnablementRepository;
    Institution onboarded;
    RemoteRoutedOrderIntake subject;

    @BeforeEach
    void setUp() {
        institutionRepository = new InMemoryInstitutionRepository();
        onboarded =
                Institution.onboardFromGrant(
                        ONBOARDED_CODE,
                        "HSBC",
                        new HubInstitutionLink(HUB_LE, HUB_INSTITUTION_CODE),
                        CLIENT_LE,
                        CounterpartyAccounts.of("CGD-HSBC-T", "CGD-HSBC-OC"));
        institutionRepository.put(onboarded);
        clientEnablementRepository = new InMemoryClientEnablementRepository();
        clientEnablementRepository.save(
                CLIENT_LE, new ClientEnablement(ONBOARDED_CODE, CURRENCY, Set.of(Tenor._3M), Set.of()));
        ExternalIdentityGateway externalIdentityGateway =
                (client, portfolio, hub) -> {
                    assertThat(client).isEqualTo(CLIENT_LE);
                    assertThat(portfolio).isEqualTo(CLIENT_PORTFOLIO);
                    assertThat(hub).isEqualTo(HUB_LE);
                    accountResolutionsInsideUnitOfWork.add(unitOfWork.isActive());
                    return resolvedAccount;
                };
        LegAHandshake handshake = new LegAHandshake(gateway, orders, outbox, unitOfWork, audit, CLOCK);
        subject =
                new RemoteRoutedOrderIntake(
                        externalIdentityGateway,
                        institutionRepository,
                        clientEnablementRepository,
                        orders,
                        outbox,
                        handshake,
                        unitOfWork,
                        audit,
                        CLOCK);
    }

    @Test
    void theOrderAndItsRequestAreCommitted_beforeTheGatewayIsCalled() {
        List<MoneyMarketOrder> storedAtSend = new ArrayList<>();
        List<InMemoryLegARequestOutbox.Row> requestsAtSend = new ArrayList<>();
        gateway.behaveAs(sent -> {
            storedAtSend.addAll(orders.all());
            requestsAtSend.addAll(outbox.rows().values());
            return new RemoteRoutingResponse.Accept(FIXED_NOW);
        });

        IntakeUseCase.Result result = subject.completeIntake(termCommand(), cgdClient());

        assertThat(storedAtSend).singleElement().satisfies(stored -> {
            assertThat(stored.getId()).isEqualTo(result.orderId());
            assertThat(stored.getStatus()).isEqualTo(OrderStatus.RECEIVED);
            assertThat(stored.getRoutingId()).isEqualTo(RoutingId.fromClientOrderId(result.orderId()));
        });
        assertThat(requestsAtSend).singleElement().satisfies(row -> {
            assertThat(row.clientOrderId()).isEqualTo(result.orderId());
            assertThat(row.open()).isTrue();
            assertThat(row.request()).isEqualTo(gateway.requests().getFirst());
        });
        assertThat(gateway.calledInsideUnitOfWork()).isFalse();
    }

    @Test
    void anErrorThrownByTheGatewayAfterTheCommit_leavesTheOrderAndItsRequestStored() {
        gateway.behaveAs(sent -> {
            throw new Error("process died during leg A");
        });

        assertThatThrownBy(() -> subject.completeIntake(termCommand(), cgdClient()))
                .hasMessage("process died during leg A");

        assertThat(orders.all()).singleElement()
                .satisfies(stored -> assertThat(stored.getStatus()).isEqualTo(OrderStatus.RECEIVED));
        assertThat(outbox.rows().values()).singleElement()
                .satisfies(row -> assertThat(row.open()).isTrue());
    }

    @Test
    void whenTheRequestCannotBeStored_noOrderIsPersisted_andNothingIsSent() {
        LegARequestOutbox failing = new LegARequestOutbox() {
            @Override
            public void schedule(UUID clientOrderId, RemoteRoutingRequest request, Instant now) {
                throw new IllegalStateException("outbox unavailable");
            }

            @Override
            public Optional<LegARequest> claimNextDue(Instant now) {
                return Optional.empty();
            }

            @Override
            public void close(RoutingId routingId) {
            }
        };
        RemoteRoutedOrderIntake intake =
                new RemoteRoutedOrderIntake(
                        (client, portfolio, hub) -> resolvedAccount,
                        institutionRepository,
                        clientEnablementRepository,
                        orders,
                        failing,
                        new LegAHandshake(gateway, orders, failing, unitOfWork, audit, CLOCK),
                        unitOfWork,
                        audit,
                        CLOCK);

        assertThatThrownBy(() -> intake.completeIntake(termCommand(), cgdClient()))
                .hasMessage("outbox unavailable");

        assertThat(orders.all()).isEmpty();
        assertThat(gateway.requests()).isEmpty();
    }

    @Test
    void accountResolutionRunsOutsideAnyUnitOfWork() {
        subject.completeIntake(termCommand(), cgdClient());

        assertThat(accountResolutionsInsideUnitOfWork).containsExactly(false);
    }

    @Test
    void theFirstRequestCountsAsTheFirstAttempt_dueAgainAfterTheInitialBackoff() {
        gateway.fail(new RemoteRoutingTransientFailureException("transient"));

        subject.completeIntake(termCommand(), cgdClient());

        assertThat(outbox.rows().values()).singleElement().satisfies(row -> {
            assertThat(row.attempts()).isEqualTo(1);
            assertThat(row.nextAttemptAt()).isAfter(FIXED_NOW);
        });
    }

    @Test
    void aStatusSetByLegBDuringTheCall_isReturned_whenTheLateAnswerIsAnAccept() {
        gateway.behaveAs(sent -> {
            legBExecutes(sent.routingId());
            return new RemoteRoutingResponse.Accept(FIXED_NOW);
        });

        IntakeUseCase.Result result = subject.completeIntake(termCommand(), cgdClient());

        assertThat(result.status()).isEqualTo(OrderStatus.EXECUTED);
        assertThat(result.newlyCreated()).isTrue();
    }

    @Test
    void aStatusSetByLegBDuringTheCall_isReturned_whenLegAStaysSilent() {
        gateway.behaveAs(sent -> {
            legBExecutes(sent.routingId());
            throw new RemoteRoutingTransientFailureException("response lost");
        });

        IntakeUseCase.Result result = subject.completeIntake(termCommand(), cgdClient());

        assertThat(result.status()).isEqualTo(OrderStatus.EXECUTED);
    }

    @Test
    void anOrderMissingAfterTheSend_isAnError() {
        gateway.behaveAs(sent -> {
            orders.remove(orders.only().getId());
            throw new RemoteRoutingTransientFailureException("no answer");
        });

        assertThatThrownBy(() -> subject.completeIntake(termCommand(), cgdClient()))
                .isInstanceOf(OrderNotFoundException.class);
    }

    @Test
    void resolvedAccount_andGatewayAccept_transitionsClientOrderToRouted_andSendsResolvedAccount() {
        IntakeUseCase.Result result = subject.completeIntake(termCommand(), cgdClient());

        assertThat(result.status()).isEqualTo(OrderStatus.ROUTED);
        assertThat(result.newlyCreated()).isTrue();

        assertThat(gateway.requests()).hasSize(1);
        RemoteRoutingRequest sent = gateway.requests().getFirst();
        assertThat(sent.portfolioNumber()).isEqualTo(RESOLVED_HUB_PORTFOLIO);
        assertThat(sent.institutionCode()).isEqualTo(HUB_INSTITUTION_CODE);
        assertThat(sent.clientCounterpartyAccount()).isEqualTo("CGD-HSBC-T");
        assertThat(sent.originatingLegalEntityCode()).isEqualTo(CLIENT_LE);
        assertThat(sent.routingId()).isNotNull();
    }

    @Test
    void unresolvedAccount_rejectsClientSideDirectly_andNeverCallsGateway() {
        resolvedAccount = Optional.empty();

        IntakeUseCase.Result result = subject.completeIntake(termCommand(), cgdClient());

        assertThat(result.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.newlyCreated()).isTrue();
        assertThat(orders.only().getRejectionOrigin()).isEqualTo(RejectionOrigin.ROUTING_FAILURE);
        assertNothingToSend();
        assertAuditedAsRefused(result);
    }

    @Test
    void gatewayRoutingFailureReject_transitionsClientOrderToRejected() {
        gateway.answer(new RemoteRoutingResponse.Reject("Delegated grant validation failed"));

        IntakeUseCase.Result result = subject.completeIntake(termCommand(), cgdClient());

        assertThat(result.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.newlyCreated()).isTrue();
        assertThat(orders.only().getRejectionOrigin()).isEqualTo(RejectionOrigin.ROUTING_FAILURE);
    }

    @Test
    void gatewayCircuitOpenException_leavesOrderReceived_silenceIsNeverTerminal() {
        gateway.fail(new RemoteRoutingCircuitOpenException("circuit open"));

        IntakeUseCase.Result result = subject.completeIntake(termCommand(), cgdClient());

        assertThat(result.status()).isEqualTo(OrderStatus.RECEIVED);
        assertThat(result.newlyCreated()).isTrue();
    }

    @Test
    void gatewayTransientFailureException_leavesOrderReceived_silenceIsNeverTerminal() {
        gateway.fail(new RemoteRoutingTransientFailureException("transient"));

        IntakeUseCase.Result result = subject.completeIntake(termCommand(), cgdClient());

        assertThat(result.status()).isEqualTo(OrderStatus.RECEIVED);
        assertThat(result.newlyCreated()).isTrue();
    }

    @Test
    void gatewayCircuitOpenException_savesReceivedOrderCarryingItsRoutingId_soLegBCanFindIt() {
        gateway.fail(new RemoteRoutingCircuitOpenException("circuit open"));

        subject.completeIntake(termCommand(), cgdClient());

        MoneyMarketOrder saved = orders.only();
        assertThat(saved.getStatus()).isEqualTo(OrderStatus.RECEIVED);
        assertThat(saved.getRoutingId()).isEqualTo(RoutingId.fromClientOrderId(saved.getId()));
    }

    @Test
    void gatewayTransientFailureException_savesReceivedOrderCarryingItsRoutingId_soLegBCanFindIt() {
        gateway.fail(new RemoteRoutingTransientFailureException("transient"));

        subject.completeIntake(termCommand(), cgdClient());

        MoneyMarketOrder saved = orders.only();
        assertThat(saved.getStatus()).isEqualTo(OrderStatus.RECEIVED);
        assertThat(saved.getRoutingId()).isEqualTo(RoutingId.fromClientOrderId(saved.getId()));
    }

    @Test
    void clientOrder_carriesTheOnboardedInstitutionAndItsDisplayName() {
        subject.completeIntake(termCommand(), cgdClient());

        MoneyMarketOrder saved = orders.only();
        assertThat(saved.getInstitutionCode()).isEqualTo(ONBOARDED_CODE);
        assertThat(saved.getCounterparty()).isEqualTo("HSBC via LOC");
    }

    @Test
    void notOnboardedInstitution_isARoutingFailure_andNoLegAIsSent() {
        IntakeUseCase.Result result = subject.completeIntake(termCommand("SG"), cgdClient());

        assertRejectedWithoutLegA(result, "not onboarded");
    }

    @Test
    void subscriptionOnAnOffboardedInstitution_isRefused_andNoLegAIsSent() {
        onboarded.offboard();

        assertRejectedWithoutLegA(subject.completeIntake(termCommand(), cgdClient()), "closed to new business");
    }

    @Test
    void subscriptionOnATenorOutsideTheClientEnablement_isRefused_andNoLegAIsSent() {
        clientEnablementRepository.save(
                CLIENT_LE, new ClientEnablement(ONBOARDED_CODE, CURRENCY, Set.of(Tenor._1M), Set.of()));

        assertRejectedWithoutLegA(subject.completeIntake(termCommand(), cgdClient()), "not enabled");
    }

    @Test
    void missingClientCounterpartyAccount_isRefused_andNoLegAIsSent() {
        onboarded.changeAccounts(CounterpartyAccounts.of(null, "CGD-HSBC-OC"));

        assertRejectedWithoutLegA(subject.completeIntake(termCommand(), cgdClient()), "Term counterparty account");
    }

    @Test
    void redemptionOnAnOffboardedInstitutionWithASwitchedOffNotice_isSent() {
        onboarded.offboard();
        IntakeUseCase.Result result = subject.completeIntake(onCallRedemptionCommand(), cgdClient());

        assertThat(result.status()).isEqualTo(OrderStatus.ROUTED);
        assertThat(gateway.requests()).hasSize(1);
        assertThat(gateway.requests().getFirst().clientCounterpartyAccount()).isEqualTo("CGD-HSBC-OC");
    }

    private void assertRejectedWithoutLegA(IntakeUseCase.Result result, String reason) {
        assertThat(result.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(orders.only().getRejectionReason()).startsWith("Routing failure").contains(reason);
        assertThat(orders.only().getRejectionOrigin()).isEqualTo(RejectionOrigin.ROUTING_FAILURE);
        assertThat(accountResolutionsInsideUnitOfWork).isEmpty();
        assertNothingToSend();
        assertAuditedAsRefused(result);
    }

    private void assertNothingToSend() {
        assertThat(outbox.rows()).isEmpty();
        assertThat(gateway.requests()).isEmpty();
    }

    private void assertAuditedAsRefused(IntakeUseCase.Result result) {
        assertThat(audit.entries())
                .containsExactly(new RecordingAuditLogger.Entry(
                        result.orderId(), "ORDER_ROUTING_REJECTED", "PORTFOLIO_MANAGEMENT"));
    }

    private void legBExecutes(RoutingId routingId) {
        MoneyMarketOrder stored =
                orders.all().stream()
                        .filter(o -> routingId.equals(o.getRoutingId()))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("leg B found no client-side order"));
        stored.markRouted(routingId, FIXED_NOW);
        stored.propagateExecutionFromHub(
                new ExecutionDetails(
                        new BigDecimal("3.5"),
                        "HSBC",
                        "HSBC",
                        FIXED_NOW,
                        new DealingReference("DL-1"),
                        new ContractNumber("CT-HUB-1")),
                stored.getCounterparty(),
                new ContractNumber("CT-CLIENT-1"),
                FIXED_NOW);
        orders.save(stored);
    }

    private ReceiveOrderCommand onCallRedemptionCommand() {
        return new ReceiveOrderCommand(
                new ExternalOrderReference("CGD-PM-2"),
                CLIENT_LE,
                OrderType.ON_CALL,
                OrderOperation.REDEMPTION,
                CLIENT_PORTFOLIO,
                CURRENCY,
                new BigDecimal("100000.00"),
                TODAY.plusDays(5),
                null,
                null,
                NoticePeriod._48H,
                new ContractNumber("CT-00042"),
                ONBOARDED_CODE);
    }

    private ReceiveOrderCommand termCommand() {
        return termCommand(ONBOARDED_CODE);
    }

    private ReceiveOrderCommand termCommand(String institutionCode) {
        return new ReceiveOrderCommand(
                new ExternalOrderReference("CGD-PM-1"),
                CLIENT_LE,
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                CLIENT_PORTFOLIO,
                CURRENCY,
                new BigDecimal("1000000.00"),
                TODAY.plusDays(5),
                new BigDecimal("3.25"),
                Tenor._3M,
                null,
                null,
                institutionCode);
    }

    private static LegalEntity cgdClient() {
        LegalEntity loc = LegalEntity.tradingHub(HUB_LE, HUB_ORG);
        return LegalEntity.tradingClient(CLIENT_LE, CLIENT_ORG, loc);
    }
}
