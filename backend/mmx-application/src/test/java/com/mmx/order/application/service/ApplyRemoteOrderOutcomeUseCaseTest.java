package com.mmx.order.application.service;

import com.mmx.order.application.port.in.RemoteOrderOutcome;
import com.mmx.order.application.port.out.OperationalSignalPort;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.ReferenceGenerator;
import com.mmx.order.application.support.InMemoryUnitOfWork;
import com.mmx.order.domain.exception.RoutedOrderPairIntegrityException;
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.DealingReference;
import com.mmx.order.domain.model.ExecutionDetails;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.NoticePeriod;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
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
 * Client-deployment (CGEG) leg-B inbound: {@code ApplyRemoteOrderOutcomeUseCase} applies a leg-B
 * {@link RemoteOrderOutcome} to the linked client-side order. It is idempotent under at-least-once
 * Kafka (re-delivery is a no-op ack; mismatched terminal surfaces as an error), and surfaces a
 * broken routed pair as {@link RoutedOrderPairIntegrityException}.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal; leg B is the authoritative lifecycle
 * mirror.
 */
@Tag("fast")
@ExtendWith(MockitoExtension.class)
class ApplyRemoteOrderOutcomeUseCaseTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-05-01T12:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
    private static final LegalEntityCode CLIENT_LE = new LegalEntityCode("CGD");
    private static final LegalEntityCode FOREIGN_LE = new LegalEntityCode("ZZZ");
    private static final ContractNumber CLIENT_CONTRACT = new ContractNumber("CN-client");
    private static final ContractNumber SOURCE_CONTRACT = new ContractNumber("CN-source");
    private static final RoutingId ROUTING_ID = RoutingId.fromClientOrderId(UUID.randomUUID());

    @Mock
    OrderRepository orderRepository;
    @Mock
    ReferenceGenerator referenceGenerator;
    @Mock
    OperationalSignalPort signalPort;

    private final InMemoryUnitOfWork unitOfWork = new InMemoryUnitOfWork();

    ApplyRemoteOrderOutcomeService subject;

    @BeforeEach
    void setUp() {
        subject = new ApplyRemoteOrderOutcomeService(orderRepository, referenceGenerator, unitOfWork, signalPort);
    }

    // ── Row lock ────────────────────────────────────────────────────────────────

    @Test
    void theOrderIsReadUnderALockAndSaved_inOneUnitOfWork() {
        MoneyMarketOrder client = receivedSubscriptionClient();
        List<String> steps = new ArrayList<>();
        lenient().when(orderRepository.findRoutedClientOrderByRoutingIdForUpdate(ROUTING_ID)).then(invocation -> {
            steps.add("locked read, in unit " + unitOfWork.started() + ": " + unitOfWork.isActive());
            return Optional.of(client);
        });
        lenient().when(orderRepository.findRoutedClientOrderByRoutingId(ROUTING_ID)).then(invocation -> {
            steps.add("unlocked read");
            return Optional.of(client);
        });
        when(orderRepository.save(any())).then(invocation -> {
            steps.add("save, in unit " + unitOfWork.started() + ": " + unitOfWork.isActive());
            return invocation.getArgument(0);
        });

        subject.apply(new RemoteOrderOutcome.Accepted(CLIENT_LE, ROUTING_ID, FIXED_NOW));

        assertThat(steps).containsExactly("locked read, in unit 1: true", "save, in unit 1: true");
    }

    // ── ACCEPTED ───────────────────────────────────────────────────────────────

    @Test
    void accepted_onReceived_closesToRouted_andSaves() {
        MoneyMarketOrder client = receivedSubscriptionClient();
        stubClient(ROUTING_ID, client);
        when(orderRepository.save(any())).then(returnsFirstArg());

        subject.apply(new RemoteOrderOutcome.Accepted(CLIENT_LE, ROUTING_ID, FIXED_NOW));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.ROUTED);
        assertThat(client.getRoutingId()).isEqualTo(ROUTING_ID);
        verify(orderRepository).save(client);
    }

    @Test
    void accepted_onReceivedCarryingItsRoutingId_closesToRouted_legAWasSilent() {
        MoneyMarketOrder client = receivedSubscriptionClient();
        client.assignRoutingId(ROUTING_ID);
        stubClient(ROUTING_ID, client);
        when(orderRepository.save(any())).then(returnsFirstArg());

        subject.apply(new RemoteOrderOutcome.Accepted(CLIENT_LE, ROUTING_ID, FIXED_NOW));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.ROUTED);
        assertThat(client.getRoutingId()).isEqualTo(ROUTING_ID);
        verify(orderRepository).save(client);
    }

    @Test
    void accepted_onAlreadyRouted_isNoOpAck_doesNotSave() {
        // Leg A delivered the accept first; leg-B ACCEPTED is benign redundancy (offset advances).
        MoneyMarketOrder client = routedSubscriptionClient();
        stubClient(client.getRoutingId(), client);

        subject.apply(new RemoteOrderOutcome.Accepted(CLIENT_LE, client.getRoutingId(), FIXED_NOW));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.ROUTED);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void accepted_onTerminal_isNoOpAck_doesNotSave() {
        // Silence already resolved terminally; a stale ACCEPTED cannot overwrite it.
        MoneyMarketOrder client = routedSubscriptionClient();
        client.propagateCancelFromHub(FIXED_NOW);
        stubClient(client.getRoutingId(), client);

        subject.apply(new RemoteOrderOutcome.Accepted(CLIENT_LE, client.getRoutingId(), FIXED_NOW));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(orderRepository, never()).save(any());
    }

    // ── EXECUTED ───────────────────────────────────────────────────────────────

    @Test
    void executed_subscription_onRouted_generatesClientContract_appliesAndSaves() {
        MoneyMarketOrder client = routedSubscriptionClient();
        stubClient(client.getRoutingId(), client);
        when(orderRepository.save(any())).then(returnsFirstArg());
        when(referenceGenerator.generateContractNumber()).thenReturn(CLIENT_CONTRACT);

        subject.apply(executed(ROUTING_ID));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.EXECUTED);
        assertThat(client.getExecutionDetails().generatedContractNumber()).isEqualTo(CLIENT_CONTRACT);
        verify(orderRepository).save(client);
    }

    @Test
    void executed_lifecycle_onRouted_reusesSourceContractNumber_doesNotGenerate() {
        MoneyMarketOrder client = routedRedemptionClient();
        stubClient(client.getRoutingId(), client);
        when(orderRepository.save(any())).then(returnsFirstArg());

        subject.apply(executed(client.getRoutingId()));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.EXECUTED);
        assertThat(client.getExecutionDetails().generatedContractNumber()).isEqualTo(SOURCE_CONTRACT);
        verify(referenceGenerator, never()).generateContractNumber();
    }

    @Test
    void executed_onAlreadyExecuted_isIdempotentNoOp_doesNotSave() {
        // At-least-once re-delivery of EXECUTED after EXECUTED — no-op ack, offset advances.
        MoneyMarketOrder client = routedSubscriptionClient();
        client.propagateExecutionFromHub(hubExecution(), client.getCounterparty(), CLIENT_CONTRACT, FIXED_NOW);
        stubClient(client.getRoutingId(), client);

        subject.apply(executed(client.getRoutingId()));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.EXECUTED);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void executed_onCancelled_throwsMismatchedTerminal_doesNotSave() {
        // Broken pair: a mismatched terminal under at-least-once Kafka is a pair-integrity violation.
        MoneyMarketOrder client = routedSubscriptionClient();
        client.propagateCancelFromHub(FIXED_NOW);
        stubClient(client.getRoutingId(), client);

        assertThatThrownBy(() -> subject.apply(executed(client.getRoutingId())))
                .isInstanceOf(RoutedOrderPairIntegrityException.class);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void executed_onReceived_throwsPairIntegrity_doesNotSave() {
        // The hub cannot have executed an order the client side never saw accepted.
        MoneyMarketOrder client = receivedSubscriptionClient();
        stubClient(ROUTING_ID, client);

        assertThatThrownBy(() -> subject.apply(executed(ROUTING_ID)))
                .isInstanceOf(RoutedOrderPairIntegrityException.class);
        assertThat(client.getStatus()).isEqualTo(OrderStatus.RECEIVED);
        verify(orderRepository, never()).save(any());
    }

    // ── CANCELLED ───────────────────────────────────────────────────────────────

    @Test
    void cancelled_onRouted_appliesAndSaves() {
        MoneyMarketOrder client = routedSubscriptionClient();
        stubClient(client.getRoutingId(), client);
        when(orderRepository.save(any())).then(returnsFirstArg());

        subject.apply(new RemoteOrderOutcome.Cancelled(CLIENT_LE, client.getRoutingId(), FIXED_NOW));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(orderRepository).save(client);
    }

    @Test
    void cancelled_onReceived_stillApplies_andSaves() {
        // Characterization: RECEIVED -> CANCELLED is a legal closer (leg B beat leg A).
        MoneyMarketOrder client = receivedSubscriptionClient();
        stubClient(ROUTING_ID, client);
        when(orderRepository.save(any())).then(returnsFirstArg());

        subject.apply(new RemoteOrderOutcome.Cancelled(CLIENT_LE, ROUTING_ID, FIXED_NOW));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(orderRepository).save(client);
    }

    @Test
    void cancelled_onAlreadyCancelled_isIdempotentNoOp_doesNotSave() {
        MoneyMarketOrder client = routedSubscriptionClient();
        client.propagateCancelFromHub(FIXED_NOW);
        stubClient(client.getRoutingId(), client);

        subject.apply(new RemoteOrderOutcome.Cancelled(CLIENT_LE, client.getRoutingId(), FIXED_NOW));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verify(orderRepository, never()).save(any());
    }

    // ── REJECTED ───────────────────────────────────────────────────────────────

    @Test
    void rejected_onRouted_appliesAndSaves() {
        MoneyMarketOrder client = routedSubscriptionClient();
        stubClient(client.getRoutingId(), client);
        when(orderRepository.save(any())).then(returnsFirstArg());

        subject.apply(new RemoteOrderOutcome.Rejected(CLIENT_LE, client.getRoutingId(), "Trader declined", FIXED_NOW));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(client.getRejectionReason()).isEqualTo("Trader declined");
        assertThat(client.getRejectionOrigin()).isEqualTo(RejectionOrigin.TRADER);
        verify(orderRepository).save(client);
    }

    @Test
    void rejected_onReceivedCarryingItsRoutingId_appliesAndSaves_legAWasSilent() {
        MoneyMarketOrder client = receivedSubscriptionClient();
        client.assignRoutingId(ROUTING_ID);
        stubClient(ROUTING_ID, client);
        when(orderRepository.save(any())).then(returnsFirstArg());

        subject.apply(new RemoteOrderOutcome.Rejected(CLIENT_LE, ROUTING_ID, "Trader declined", FIXED_NOW));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.REJECTED);
        verify(orderRepository).save(client);
    }

    @Test
    void rejected_onAlreadyRejected_isIdempotentNoOp_doesNotSave() {
        MoneyMarketOrder client = routedSubscriptionClient();
        client.propagateRejectFromHub("Trader declined", FIXED_NOW);
        stubClient(client.getRoutingId(), client);

        subject.apply(new RemoteOrderOutcome.Rejected(CLIENT_LE, client.getRoutingId(), "Trader declined", FIXED_NOW));

        assertThat(client.getStatus()).isEqualTo(OrderStatus.REJECTED);
        verify(orderRepository, never()).save(any());
    }

    // ── Refused by leg A ────────────────────────────────────────────────────────

    @ParameterizedTest
    @NullSource
    @EnumSource(value = RejectionOrigin.class, names = "ROUTING_FAILURE")
    void accepted_onAnOrderLegARefused_changesNothing_andSignalsOnce(RejectionOrigin origin) {
        MoneyMarketOrder client = refusedClient(origin);
        stubClient(ROUTING_ID, client);
        RemoteOrderOutcome.Accepted accepted = new RemoteOrderOutcome.Accepted(CLIENT_LE, ROUTING_ID, FIXED_NOW);

        subject.apply(accepted);

        assertThat(client.getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(client.getRejectionReason()).isEqualTo("Grant violation");
        assertThat(client.getRejectionOrigin()).isEqualTo(origin);
        verify(orderRepository, never()).save(any());
        verify(signalPort).emitAcceptedForRefusedOrder(accepted);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"ROUTED", "EXECUTED", "CANCELLED", "REJECTED"})
    void accepted_onAnOrderLegARoutedOrTheTraderClosed_changesNothing_andStaysSilent(OrderStatus status) {
        MoneyMarketOrder client = routedSubscriptionClient();
        switch (status) {
            case EXECUTED -> client.propagateExecutionFromHub(
                    hubExecution(), client.getCounterparty(), CLIENT_CONTRACT, FIXED_NOW);
            case CANCELLED -> client.propagateCancelFromHub(FIXED_NOW);
            case REJECTED -> client.propagateRejectFromHub("Trader declined", FIXED_NOW);
            default -> { }
        }
        stubClient(ROUTING_ID, client);

        subject.apply(new RemoteOrderOutcome.Accepted(CLIENT_LE, ROUTING_ID, FIXED_NOW));

        assertThat(client.getStatus()).isEqualTo(status);
        verify(orderRepository, never()).save(any());
        verifyNoInteractions(signalPort);
    }

    @Test
    void executed_onAnOrderLegARefused_isABrokenPair_doesNotSave() {
        stubClient(ROUTING_ID, refusedClient(RejectionOrigin.ROUTING_FAILURE));
        when(referenceGenerator.generateContractNumber()).thenReturn(CLIENT_CONTRACT);

        assertThatThrownBy(() -> subject.apply(executed(ROUTING_ID)))
                .isInstanceOf(RoutedOrderPairIntegrityException.class);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void cancelled_onAnOrderLegARefused_isABrokenPair_doesNotSave() {
        stubClient(ROUTING_ID, refusedClient(RejectionOrigin.ROUTING_FAILURE));

        assertThatThrownBy(() -> subject.apply(new RemoteOrderOutcome.Cancelled(CLIENT_LE, ROUTING_ID, FIXED_NOW)))
                .isInstanceOf(RoutedOrderPairIntegrityException.class);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void rejected_onAnOrderLegARefused_keepsItsReasonAndOrigin() {
        MoneyMarketOrder client = refusedClient(RejectionOrigin.ROUTING_FAILURE);
        stubClient(ROUTING_ID, client);

        subject.apply(new RemoteOrderOutcome.Rejected(CLIENT_LE, ROUTING_ID, "Trader declined", FIXED_NOW));

        assertThat(client.getRejectionReason()).isEqualTo("Grant violation");
        assertThat(client.getRejectionOrigin()).isEqualTo(RejectionOrigin.ROUTING_FAILURE);
        verify(orderRepository, never()).save(any());
    }

    // ── Broken pair ─────────────────────────────────────────────────────────────

    @Test
    void missingClientOrder_throwsPairIntegrity_doesNotSave() {
        when(orderRepository.findRoutedClientOrderByRoutingIdForUpdate(ROUTING_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> subject.apply(executed(ROUTING_ID)))
                .isInstanceOf(RoutedOrderPairIntegrityException.class);
        verify(orderRepository, never()).save(any());
    }

    @Test
    void foreignOriginatingLegalEntity_throwsPairIntegrity_doesNotSave() {
        MoneyMarketOrder client = routedSubscriptionClient();
        stubClient(client.getRoutingId(), client);

        RemoteOrderOutcome.Executed foreignOutcome =
                new RemoteOrderOutcome.Executed(FOREIGN_LE, client.getRoutingId(), hubExecution(), FIXED_NOW);

        assertThatThrownBy(() -> subject.apply(foreignOutcome))
                .isInstanceOf(RoutedOrderPairIntegrityException.class);
        verify(orderRepository, never()).save(any());
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    private void stubClient(RoutingId routingId, MoneyMarketOrder client) {
        when(orderRepository.findRoutedClientOrderByRoutingIdForUpdate(routingId))
                .thenReturn(Optional.of(client));
    }

    /** A client-side order that leg A refused; {@code origin} is null for one rejected before origins were kept. */
    private static MoneyMarketOrder refusedClient(RejectionOrigin origin) {
        MoneyMarketOrder client = receivedSubscriptionClient();
        client.assignRoutingId(ROUTING_ID);
        client.rejectAsRoutingFailure("Grant violation", FIXED_NOW);
        return origin != null ? client : MoneyMarketOrder.reconstitute(
                client.getId(), client.getExternalOrderReference(), client.getLegalEntityCode(),
                client.getOrderType(), client.getOrderOperation(), client.getPortfolioNumber(), client.getCurrency(),
                client.getAmount(), client.getValueDate(), client.getMinimumRate(), client.getTenor(),
                client.getNoticePeriod(), client.getSourceContractNumber(), client.getInstitutionCode(),
                client.getCounterparty(), client.getStatus(), client.getAssignment(), client.getExecutionDetails(),
                client.getRejectionReason(), null, client.getHandoffStatus(), client.getRoutingId(),
                client.getOriginatingLegalEntityCode(), client.getOriginatingExternalOrderReference(),
                client.getCreatedAt(), client.getUpdatedAt());
    }

    private static RemoteOrderOutcome.Executed executed(RoutingId routingId) {
        return new RemoteOrderOutcome.Executed(CLIENT_LE, routingId, hubExecution(), FIXED_NOW);
    }

    private static ExecutionDetails hubExecution() {
        return new ExecutionDetails(
                new BigDecimal("3.55"),
                "BNP via LOC",
                "BNP",
                FIXED_NOW,
                new DealingReference("DL-hub"),
                new ContractNumber("CN-hub"));
    }

    private static MoneyMarketOrder receivedSubscriptionClient() {
        return MoneyMarketOrder.create(
                new ExternalOrderReference("CGD-PM-" + UUID.randomUUID()),
                CLIENT_LE,
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                new PortfolioNumber("CGD-EUR-77"),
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

    private static MoneyMarketOrder routedSubscriptionClient() {
        MoneyMarketOrder client = receivedSubscriptionClient();
        client.markRouted(ROUTING_ID, FIXED_NOW);
        return client;
    }

    private static MoneyMarketOrder routedRedemptionClient() {
        MoneyMarketOrder client = MoneyMarketOrder.create(
                new ExternalOrderReference("CGD-PM-" + UUID.randomUUID()),
                CLIENT_LE,
                OrderType.ON_CALL,
                OrderOperation.REDEMPTION,
                new PortfolioNumber("CGD-EUR-78"),
                "EUR",
                new BigDecimal("500000.00"),
                TODAY.plusDays(2),
                null,
                null,
                NoticePeriod._24H,
                SOURCE_CONTRACT,
                "BNP",
                "BNP via LOC",
                TODAY);
        client.markRouted(RoutingId.fromClientOrderId(client.getId()), FIXED_NOW);
        return client;
    }
}
