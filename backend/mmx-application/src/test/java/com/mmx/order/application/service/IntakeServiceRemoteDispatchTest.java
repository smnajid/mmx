package com.mmx.order.application.service;

import com.mmx.order.application.command.ReceiveOrderCommand;
import com.mmx.order.application.port.in.IntakeUseCase;
import com.mmx.order.application.port.out.AuditLogger;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.DelegatedGrantDirectory;
import com.mmx.order.application.port.out.ExternalIdentityGateway;
import com.mmx.order.application.port.out.GlobalAccountDirectory;
import com.mmx.order.application.port.out.GrantResolution;
import com.mmx.order.application.port.out.HubLocalityResolver;
import com.mmx.order.application.port.out.InstitutionRepository;
import com.mmx.order.application.port.out.LegalEntityRepository;
import com.mmx.order.application.port.out.ManagedCurrencyRepository;
import com.mmx.order.application.port.out.OpenPositionPort;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.OrganisationRepository;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.support.FakeRemoteRoutingGateway;
import com.mmx.order.application.support.InMemoryClientEnablementRepository;
import com.mmx.order.application.support.InMemoryLegARequestOutbox;
import com.mmx.order.application.support.InMemoryOrderRepository;
import com.mmx.order.application.support.InMemoryUnitOfWork;
import com.mmx.order.application.support.RecordingAuditLogger;
import com.mmx.order.domain.exception.DuplicateClientOrderException;
import com.mmx.order.domain.model.ClientEnablement;
import com.mmx.order.domain.model.CounterpartyAccounts;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.HubInstitutionLink;
import com.mmx.order.domain.model.Institution;
import com.mmx.order.domain.model.HubLocality;
import com.mmx.order.domain.model.LegalEntity;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.ManagedCurrency;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.NoticePeriod;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.Organisation;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.Tenor;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies the dispatch decision in {@link IntakeService#receiveRouted}: when the connected hub is
 * remote, intake delegates to {@link RemoteRoutedOrderIntake} and never touches the local-routing
 * path (no local grant directory, no local account directory, no local hub-order persistence). The
 * remote client does read its own onboarded institution, which it stores locally.
 *
 * <p>Spec: {@code order-routing} — remote routed order intake; design D1/D3/D7.
 */
@Tag("fast")
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class IntakeServiceRemoteDispatchTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-05-01T12:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
    private static final OrganisationCode CGEG_ORG = new OrganisationCode("CGEG");
    private static final LegalEntityCode CGD = new LegalEntityCode("CGD");
    private static final LegalEntityCode LOC = new LegalEntityCode("LOC");

    @Mock OrderRepository orderRepository;
    @Mock AuditLogger auditLogger;
    @Mock Clock clock;
    @Mock ManagedCurrencyRepository managedCurrencyRepository;
    @Mock InstitutionRepository institutionRepository;
    @Mock OpenPositionPort openPositionPort;
    @Mock OrganisationRepository organisationRepository;
    @Mock LegalEntityRepository legalEntityRepository;
    @Mock GlobalAccountDirectory globalAccountDirectory;
    @Mock DelegatedGrantDirectory delegatedGrantDirectory;
    @Mock ExternalIdentityGateway externalIdentityGateway;

    private final InMemoryUnitOfWork unitOfWork = new InMemoryUnitOfWork();
    private final InMemoryOrderRepository orders = new InMemoryOrderRepository(unitOfWork);
    private final InMemoryLegARequestOutbox outbox = new InMemoryLegARequestOutbox(unitOfWork);
    private final RecordingAuditLogger audit = new RecordingAuditLogger(unitOfWork);
    private final FakeRemoteRoutingGateway gateway = new FakeRemoteRoutingGateway(unitOfWork);
    /** Runs while the account is being resolved: after the duplicate check, before anything is saved. */
    private Runnable duringAccountResolution = () -> {};
    private Optional<PortfolioNumber> resolvedAccount = Optional.of(new PortfolioNumber("LOC-EUR-001"));

    IntakeService subject;

    @BeforeEach
    void setUp() {
        when(clock.now()).thenReturn(FIXED_NOW);
        when(clock.today()).thenReturn(TODAY);
        when(orderRepository.save(any())).thenAnswer(returnsFirstArg());
        when(orderRepository.findByLegalEntityAndExternalReference(any(), any()))
                .thenReturn(Optional.empty());
        when(organisationRepository.findByCode(CGEG_ORG))
                .thenReturn(Optional.of(new Organisation(CGEG_ORG)));

        LegalEntity hub = LegalEntity.tradingHub(LOC, new OrganisationCode("LODH"));
        LegalEntity client = LegalEntity.tradingClient(CGD, CGEG_ORG, hub);
        when(legalEntityRepository.findByCode(CGD)).thenReturn(Optional.of(client));
        when(legalEntityRepository.belongsToOrganisation(CGD, CGEG_ORG)).thenReturn(true);

        when(externalIdentityGateway.resolveHubSidePortfolioNumber(any(), any(), any()))
                .thenAnswer(invocation -> {
                    duringAccountResolution.run();
                    return resolvedAccount;
                });

        when(institutionRepository.findByInstitutionCode("HSBC-01"))
                .thenReturn(Optional.of(
                        Institution.onboardFromGrant(
                                "HSBC-01",
                                "HSBC",
                                new HubInstitutionLink(LOC, "HSBC"),
                                CGD,
                                CounterpartyAccounts.of("CGD-HSBC-T", "CGD-HSBC-OC"))));
        InMemoryClientEnablementRepository remoteEnablement = new InMemoryClientEnablementRepository();
        remoteEnablement.save(CGD, new ClientEnablement("HSBC-01", "EUR", Set.of(Tenor._3M), Set.of()));

        subject = remoteSubject(orders);
    }

    private IntakeService remoteSubject(OrderRepository repository) {
        InMemoryClientEnablementRepository remoteEnablement = new InMemoryClientEnablementRepository();
        remoteEnablement.save(CGD, new ClientEnablement("HSBC-01", "EUR", Set.of(Tenor._3M), Set.of()));
        RemoteRoutedOrderIntake remoteIntake =
                new RemoteRoutedOrderIntake(
                        externalIdentityGateway,
                        institutionRepository,
                        remoteEnablement,
                        repository,
                        outbox,
                        new LegAHandshake(gateway, repository, outbox, unitOfWork, audit, clock),
                        unitOfWork,
                        audit,
                        clock);
        return service(repository, audit, code -> HubLocality.REMOTE, remoteIntake);
    }

    private IntakeService localSubject() {
        return service(orderRepository, auditLogger, code -> HubLocality.LOCAL, null);
    }

    private IntakeService service(
            OrderRepository repository,
            AuditLogger logger,
            HubLocalityResolver resolver,
            RemoteRoutedOrderIntake remoteIntake) {
        InMemoryClientEnablementRepository localEnablement = new InMemoryClientEnablementRepository();
        localEnablement.save(CGD, new ClientEnablement("HSBC-01", "EUR", Set.of(Tenor._3M), Set.of()));
        RoutedOrderIntake localIntake =
                new RoutedOrderIntake(
                        delegatedGrantDirectory,
                        globalAccountDirectory,
                        institutionRepository,
                        localEnablement,
                        repository,
                        clock);
        return new IntakeService(
                repository,
                managedCurrencyRepository,
                institutionRepository,
                openPositionPort,
                organisationRepository,
                legalEntityRepository,
                CGEG_ORG,
                localIntake,
                logger,
                clock,
                unitOfWork,
                resolver,
                remoteIntake);
    }

    @Test
    void receiveRouted_remoteHub_delegatesToRemoteIntake_neverTouchesLocalPath() {
        ReceiveOrderCommand command = termSubscribeCommand();

        IntakeUseCase.Result result = subject.receive(command);

        assertThat(result.newlyCreated()).isTrue();
        assertThat(result.status()).isEqualTo(OrderStatus.ROUTED);

        assertThat(gateway.requests()).hasSize(1);
        verify(externalIdentityGateway).resolveHubSidePortfolioNumber(any(), any(), any());
        verify(delegatedGrantDirectory, never()).resolveTenor(any(), any(), any(), any(), any());
        verify(globalAccountDirectory, never()).resolve(any(), any(), any());
    }

    @Test
    void receiveRouted_remoteHub_lifecycleMismatch_isRejectedBeforeAnyLegASend() {
        orders.putExecutedSubscription(
                "CT-00042",
                new com.mmx.order.application.port.out.ExecutedSubscriptionContractInfo(
                        "EUR", NoticePeriod._24H, "OTHER-01", "Other via LOC"));
        ReceiveOrderCommand increase =
                new ReceiveOrderCommand(
                        new ExternalOrderReference("CGD-PM-INC"),
                        CGD,
                        OrderType.ON_CALL,
                        OrderOperation.INCREASE,
                        new PortfolioNumber("CGD-EUR-001"),
                        "EUR",
                        new BigDecimal("100000.00"),
                        TODAY.plusDays(5),
                        null,
                        null,
                        NoticePeriod._24H,
                        new com.mmx.order.domain.model.ContractNumber("CT-00042"),
                        "HSBC-01");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> subject.receive(increase))
                .isInstanceOf(com.mmx.order.domain.exception.InvalidOrderException.class)
                .hasMessageContaining("must match the source contract institution");
        assertThat(gateway.requests()).isEmpty();
        assertThat(orders.all()).isEmpty();
    }

    @Test
    void receiveRouted_localHub_usesLocalIntake_neverTouchesRemotePath() {
        subject = localSubject();

        givenALocalPairThatRoutes();

        ReceiveOrderCommand command = termSubscribeCommand();
        subject.receive(command);

        verify(institutionRepository).findByInstitutionCode("HSBC-01");
        assertThat(gateway.requests()).isEmpty();
        verify(externalIdentityGateway, never()).resolveHubSidePortfolioNumber(any(), any(), any());
    }

    @Test
    void remoteRouting_isAuditedOnce() {
        IntakeUseCase.Result result = subject.receive(termSubscribeCommand());

        assertThat(audit.entries())
                .containsExactly(new RecordingAuditLogger.Entry(
                        result.orderId(), "ORDER_ROUTED", "PORTFOLIO_MANAGEMENT"));
    }

    @Test
    void aRepeatWhileTheGatewayIsBlocked_isAnsweredAsADuplicate_andSendsNothing() {
        List<IntakeUseCase.Result> repeats = new ArrayList<>();
        gateway.behaveAs(sent -> {
            // Portfolio Management submits the same reference again before the hub answers the first one.
            if (gateway.requests().size() == 1) {
                repeats.add(subject.receive(termSubscribeCommand()));
            }
            return new RemoteRoutingResponse.Accept(FIXED_NOW);
        });

        IntakeUseCase.Result first = subject.receive(termSubscribeCommand());

        assertThat(repeats)
                .containsExactly(new IntakeUseCase.Result(first.orderId(), OrderStatus.RECEIVED, false));
        assertThat(gateway.requests()).hasSize(1);
        assertThat(orders.all()).hasSize(1);
        assertThat(first.status()).isEqualTo(OrderStatus.ROUTED);
    }

    @Test
    void aSubmissionThatLosesTheRaceToBeSaved_isAnsweredAsADuplicate_andAuditedAsOne() {
        assertTheLoserOfASaveRaceIsADuplicate(OrderStatus.ROUTED);
        assertThat(gateway.requests()).hasSize(1);
        assertThat(outbox.rows()).hasSize(1);
    }

    @Test
    void aRefusedSubmissionThatLosesTheRaceToBeSaved_isAlsoAnsweredAsADuplicate() {
        resolvedAccount = Optional.empty();

        assertTheLoserOfASaveRaceIsADuplicate(OrderStatus.REJECTED);
        assertThat(gateway.requests()).isEmpty();
    }

    /** Both submissions pass the duplicate check; the one started second saves first. */
    private void assertTheLoserOfASaveRaceIsADuplicate(OrderStatus status) {
        List<IntakeUseCase.Result> winners = new ArrayList<>();
        duringAccountResolution = () -> {
            duringAccountResolution = () -> {};
            winners.add(subject.receive(termSubscribeCommand()));
        };

        IntakeUseCase.Result loser = subject.receive(termSubscribeCommand());

        assertThat(winners).hasSize(1);
        IntakeUseCase.Result winner = winners.getFirst();
        assertThat(winner.newlyCreated()).isTrue();
        assertThat(loser).isEqualTo(new IntakeUseCase.Result(winner.orderId(), status, false));
        assertThat(orders.all()).hasSize(1);
        assertThat(audit.entries()).last().isEqualTo(new RecordingAuditLogger.Entry(
                winner.orderId(), "DUPLICATE_RECEIVE_IGNORED", "PORTFOLIO_MANAGEMENT"));
    }

    @Test
    void aDuplicateSignalWithNoStoredOrder_isNotSwallowed() {
        DuplicateClientOrderException collision = new DuplicateClientOrderException("collision", null);
        when(orderRepository.saveNewClientOrder(any())).thenThrow(collision);
        IntakeService unexplained = remoteSubject(orderRepository);

        assertThatThrownBy(() -> unexplained.receive(termSubscribeCommand())).isSameAs(collision);
    }

    @Test
    void localRouting_runsInOneUnitOfWork() {
        givenALocalPairThatRoutes();
        List<Boolean> savedInside = new ArrayList<>();
        when(orderRepository.save(any())).thenAnswer(invocation -> {
            savedInside.add(unitOfWork.isActive());
            return invocation.getArgument(0);
        });

        localSubject().receive(termSubscribeCommand());

        assertThat(savedInside).containsExactly(true, true);
        assertThat(unitOfWork.started()).isEqualTo(1);
    }

    @Test
    void nativeHubIntake_runsInOneUnitOfWork() {
        givenALocalPairThatRoutes();
        when(legalEntityRepository.findByCode(LOC))
                .thenReturn(Optional.of(LegalEntity.tradingHub(LOC, CGEG_ORG)));
        when(legalEntityRepository.belongsToOrganisation(LOC, CGEG_ORG)).thenReturn(true);
        when(institutionRepository.findByInstitutionCode("HSBC"))
                .thenReturn(Optional.of(Institution.createNative(
                        "HSBC", "HSBC", LOC, CounterpartyAccounts.of("LOC-HSBC-T", "LOC-HSBC-OC"))));
        List<Boolean> savedInside = new ArrayList<>();
        when(orderRepository.save(any())).thenAnswer(invocation -> {
            savedInside.add(unitOfWork.isActive());
            return invocation.getArgument(0);
        });
        ReceiveOrderCommand nativeOrder =
                new ReceiveOrderCommand(
                        new ExternalOrderReference("LOC-PM-1"),
                        LOC,
                        OrderType.TERM,
                        OrderOperation.SUBSCRIPTION,
                        new PortfolioNumber("LOC-EUR-001"),
                        "EUR",
                        new BigDecimal("1000000.00"),
                        TODAY.plusDays(5),
                        new BigDecimal("3.25"),
                        Tenor._3M,
                        null,
                        null,
                        "HSBC");

        localSubject().receive(nativeOrder);

        assertThat(savedInside).containsExactly(true);
        assertThat(unitOfWork.started()).isEqualTo(1);
    }

    private void givenALocalPairThatRoutes() {
        when(managedCurrencyRepository.findByCode("EUR"))
                .thenReturn(Optional.of(permissiveEur()));
        when(institutionRepository.findByInstitutionCode("HSBC"))
                .thenReturn(Optional.of(Institution.createNative(
                        "HSBC", "HSBC", LOC, CounterpartyAccounts.of("LOC-HSBC-T", "LOC-HSBC-OC"))));
        when(globalAccountDirectory.resolve(any(), any(), any()))
                .thenReturn(Optional.of(new com.mmx.order.domain.model.GlobalAccount(
                        CGD, LOC, "EUR", "LOC-EUR-001")));
        when(delegatedGrantDirectory.resolveTenor(any(), any(), any(), any(), any()))
                .thenReturn(GrantResolution.GRANTED);
    }

    private static ReceiveOrderCommand termSubscribeCommand() {
        return new ReceiveOrderCommand(
                new ExternalOrderReference("CGD-PM-1"),
                CGD,
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                new PortfolioNumber("CGD-EUR-001"),
                "EUR",
                new BigDecimal("1000000.00"),
                TODAY.plusDays(5),
                new BigDecimal("3.25"),
                Tenor._3M,
                null,
                null,
                "HSBC-01");
    }

    private static ManagedCurrency permissiveEur() {
        return new ManagedCurrency(
                "EUR",
                true,
                new BigDecimal("1.00"),
                new BigDecimal("1.00"),
                EnumSet.allOf(Tenor.class),
                EnumSet.allOf(NoticePeriod.class));
    }
}
