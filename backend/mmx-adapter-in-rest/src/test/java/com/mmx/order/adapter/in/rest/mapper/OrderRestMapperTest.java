package com.mmx.order.adapter.in.rest.mapper;

import com.mmx.order.adapter.in.rest.generated.model.ExecuteOrderRequest;
import com.mmx.order.adapter.in.rest.generated.model.ReceiveOrderRequest;
import com.mmx.order.application.service.HubResponsePolicyService;
import com.mmx.order.application.service.HubResponseThresholds;
import com.mmx.order.domain.model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
@Tag("fast")

class OrderRestMapperTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
    private static final Instant NOW = Instant.parse("2026-05-01T12:00:00Z");

    OrderRestMapper mapper;

    @BeforeEach
    void setUp() {
        mapper = new OrderRestMapper(status -> switch (status) {
            case RECEIVED -> Optional.of(Duration.ofMinutes(7));
            case ROUTED -> Optional.of(Duration.ofHours(3));
            default -> Optional.empty();
        });
    }

    @Test
    void toSummary_exposesTenorCodeNotEnumName() {
        MoneyMarketOrder order = receivedTerm();

        var summary = mapper.toSummary(order);

        assertThat(summary.getTenor()).isEqualTo("3M");
        assertThat(summary.getHandoffStatus()).isNull();
    }

    @Test
    void toSummary_includesHandoffForExecutedOnly() {
        MoneyMarketOrder order = executedWithHandoff();

        var summary = mapper.toSummary(order);

        assertThat(summary.getHandoffStatus()).isNotNull();
        assertThat(summary.getHandoffStatus().name()).isEqualTo("PENDING");
        assertThat(summary.getCounterparty()).isEqualTo("BankCo");
    }

    @Test
    void toSummary_carriesExecutedRateAndRejectionReasonWhenSet() {
        var executed = mapper.toSummary(executedWithHandoff());
        assertThat(executed.getExecutedRate()).isEqualTo(3.55);
        assertThat(executed.getRejectionReason()).isNull();

        var received = mapper.toSummary(receivedTerm());
        assertThat(received.getExecutedRate()).isNull();
        assertThat(received.getRejectionReason()).isNull();
    }

    @Test
    void toSummary_carriesRejectionReasonForRejectedOrder() {
        MoneyMarketOrder order = receivedTerm();
        order.rejectAsRoutingFailure("Hub unreachable", NOW);

        var summary = mapper.toSummary(order);

        assertThat(summary.getStatus().name()).isEqualTo("REJECTED");
        assertThat(summary.getRejectionReason()).isEqualTo("Hub unreachable");
    }

    @Test
    void toSummaryAndToDetails_carryRoutingFailureRejectionOrigin() {
        MoneyMarketOrder order = receivedTerm();
        order.rejectAsRoutingFailure("Hub unreachable", NOW);

        assertThat(mapper.toSummary(order).getRejectionOrigin())
                .isEqualTo(com.mmx.order.adapter.in.rest.generated.model.RejectionOrigin.ROUTING_FAILURE);
        assertThat(mapper.toDetails(order).getRejectionOrigin())
                .isEqualTo(com.mmx.order.adapter.in.rest.generated.model.RejectionOrigin.ROUTING_FAILURE);
    }

    @Test
    void toSummaryAndToDetails_carryTraderRejectionOrigin() {
        MoneyMarketOrder order = receivedTerm();
        order.reject(new TraderId("trader-a"), "Declined", NOW);

        assertThat(mapper.toSummary(order).getRejectionOrigin())
                .isEqualTo(com.mmx.order.adapter.in.rest.generated.model.RejectionOrigin.TRADER);
        assertThat(mapper.toDetails(order).getRejectionOrigin())
                .isEqualTo(com.mmx.order.adapter.in.rest.generated.model.RejectionOrigin.TRADER);
    }

    @Test
    void toSummaryAndToDetails_leaveRejectionOriginNullWhenNotRejected() {
        MoneyMarketOrder order = receivedTerm();

        assertThat(mapper.toSummary(order).getRejectionOrigin()).isNull();
        assertThat(mapper.toDetails(order).getRejectionOrigin()).isNull();
    }

    @Test
    void toSummaryAndToDetails_leaveRejectionOriginNullForRejectedOrderWithUnknownOrigin() {
        MoneyMarketOrder historical = MoneyMarketOrder.reconstitute(
                UUID.randomUUID(),
                new ExternalOrderReference("PM-HIST-1"),
                new LegalEntityCode("LOC"),
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                new PortfolioNumber("PF-001"),
                "EUR",
                new BigDecimal("1000000.00"),
                TODAY.plusDays(3),
                new BigDecimal("3.25000000"),
                Tenor._3M,
                null,
                null,
                "BNKCO",
                "BankCo",
                OrderStatus.REJECTED,
                null,
                null,
                "pre-origin-tracking",
                null,
                null,
                null,
                null,
                null,
                NOW,
                NOW);

        assertThat(mapper.toSummary(historical).getRejectionOrigin()).isNull();
        assertThat(mapper.toDetails(historical).getRejectionOrigin()).isNull();
    }

    @Test
    void toSummaryAndToDetails_carryWaitAndReceivedThresholdWhileLegAIsSilent() {
        MoneyMarketOrder order = clientSideReceived();

        var summary = mapper.toSummary(order);
        var details = mapper.toDetails(order);

        OffsetDateTime createdAt = OffsetDateTime.ofInstant(order.getCreatedAt(), ZoneOffset.UTC);
        assertThat(summary.getAwaitingHubSince()).isEqualTo(createdAt);
        assertThat(summary.getHubResponseOverdueAfter()).isEqualTo("PT7M");
        assertThat(details.getAwaitingHubSince()).isEqualTo(createdAt);
        assertThat(details.getHubResponseOverdueAfter()).isEqualTo("PT7M");
    }

    @Test
    void toSummaryAndToDetails_carryWaitAndRoutedThresholdWhileLegBIsPending() {
        MoneyMarketOrder order = clientSideReceived();
        order.markRouted(order.getRoutingId(), NOW);

        var summary = mapper.toSummary(order);
        var details = mapper.toDetails(order);

        OffsetDateTime createdAt = OffsetDateTime.ofInstant(order.getCreatedAt(), ZoneOffset.UTC);
        assertThat(summary.getAwaitingHubSince()).isEqualTo(createdAt);
        assertThat(summary.getHubResponseOverdueAfter()).isEqualTo("PT3H");
        assertThat(details.getAwaitingHubSince()).isEqualTo(createdAt);
        assertThat(details.getHubResponseOverdueAfter()).isEqualTo("PT3H");
    }

    @Test
    void toSummaryAndToDetails_omitWaitForHubSideReceivedOrder() {
        MoneyMarketOrder order = MoneyMarketOrder.createHubSideFromRouting(
                new RoutedHubOrderDraft(
                        new LegalEntityCode("LOC"),
                        new PortfolioNumber("PF-1"),
                        "BNKCO",
                        "BankCo",
                        "EUR",
                        new BigDecimal("1000000.00"),
                        TODAY.plusDays(3),
                        OrderType.TERM,
                        OrderOperation.SUBSCRIPTION,
                        Tenor._3M,
                        null,
                        new BigDecimal("3.25000000"),
                        null,
                        RoutingId.fromClientOrderId(UUID.randomUUID()),
                        new LegalEntityCode("PAR"),
                        new ExternalOrderReference("PM-T-1")),
                TODAY);

        var summary = mapper.toSummary(order);
        var details = mapper.toDetails(order);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.RECEIVED);
        assertThat(summary.getAwaitingHubSince()).isNull();
        assertThat(summary.getHubResponseOverdueAfter()).isNull();
        assertThat(details.getAwaitingHubSince()).isNull();
        assertThat(details.getHubResponseOverdueAfter()).isNull();
    }

    @Test
    void toSummaryAndToDetails_omitWaitForExecutedClientSideOrder() {
        MoneyMarketOrder order = clientSideReceived();
        order.markRouted(order.getRoutingId(), NOW);
        order.propagateExecutionFromHub(
                new ExecutionDetails(
                        new BigDecimal("3.55000000"),
                        "Hub counterparty",
                        "HUB-01",
                        NOW,
                        new DealingReference("DL-1"),
                        new ContractNumber("CN-1")),
                "BankCo",
                new ContractNumber("CN-2"),
                NOW);

        var summary = mapper.toSummary(order);
        var details = mapper.toDetails(order);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.EXECUTED);
        assertThat(summary.getAwaitingHubSince()).isNull();
        assertThat(summary.getHubResponseOverdueAfter()).isNull();
        assertThat(details.getAwaitingHubSince()).isNull();
        assertThat(details.getHubResponseOverdueAfter()).isNull();
    }

    @Test
    void toSummaryAndToDetails_omitBothWaitFieldsWhenThePolicyHasNoThreshold() {
        var mapperWithoutThreshold = new OrderRestMapper(status -> Optional.empty());
        MoneyMarketOrder order = clientSideReceived();

        var summary = mapperWithoutThreshold.toSummary(order);
        var details = mapperWithoutThreshold.toDetails(order);

        assertThat(summary.getAwaitingHubSince()).isNull();
        assertThat(summary.getHubResponseOverdueAfter()).isNull();
        assertThat(details.getAwaitingHubSince()).isNull();
        assertThat(details.getHubResponseOverdueAfter()).isNull();
    }

    /**
     * The domain says which statuses are awaiting the hub and the policy says which have a threshold. A status
     * in the first set but not the second would silently drop both fields, so the real policy is used here.
     */
    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    void toSummaryAndToDetails_carryWaitFieldsExactlyWhenTheDomainIsAwaitingTheHub(OrderStatus status) {
        var mapperWithRealPolicy = new OrderRestMapper(new HubResponsePolicyService(
                new HubResponseThresholds(Duration.ofMinutes(5), Duration.ofHours(4))));
        MoneyMarketOrder order = clientSideIn(status);
        boolean awaiting = order.awaitingHubSince().isPresent();

        var summary = mapperWithRealPolicy.toSummary(order);
        var details = mapperWithRealPolicy.toDetails(order);

        assertThat(summary.getAwaitingHubSince() != null).as("summary awaitingHubSince").isEqualTo(awaiting);
        assertThat(summary.getHubResponseOverdueAfter() != null)
                .as("summary hubResponseOverdueAfter").isEqualTo(awaiting);
        assertThat(details.getAwaitingHubSince() != null).as("details awaitingHubSince").isEqualTo(awaiting);
        assertThat(details.getHubResponseOverdueAfter() != null)
                .as("details hubResponseOverdueAfter").isEqualTo(awaiting);
    }

    @Test
    void toDetails_mapsExecutionBlockWithoutHandoffField() {
        MoneyMarketOrder order = executedWithHandoff();

        var details = mapper.toDetails(order);

        assertThat(details.getExecutedRate()).isEqualTo(3.55);
        assertThat(details.getDealingReference()).isEqualTo("DL-1");
        assertThat(details.getAssignedTraderId()).isEqualTo("trader-a");
    }

    @Test
    void toDetails_mapsAssignedFields() {
        MoneyMarketOrder order = receivedTerm();
        order.assign(new TraderId("trader-a"), NOW);

        var details = mapper.toDetails(order);

        assertThat(details.getStatus().name()).isEqualTo("ASSIGNED");
        assertThat(details.getAssignedTraderId()).isEqualTo("trader-a");
        assertThat(details.getAssignedAt()).isNotNull();
    }

    @Test
    void toCommand_mapsReceiveRequestNoticePeriod() {
        var request = new ReceiveOrderRequest();
        request.setExternalOrderReference("PM-IN-1");
        request.setLegalEntityCode("LOC");
        request.setOrderType(com.mmx.order.adapter.in.rest.generated.model.OrderType.TERM);
        request.setOrderOperation(com.mmx.order.adapter.in.rest.generated.model.OrderOperation.SUBSCRIPTION);
        request.setPortfolioNumber("PF-1");
        request.setCurrency("EUR");
        request.setAmount(1_000_000.0);
        request.setValueDate(TODAY.plusDays(2));
        request.setNoticePeriod(com.mmx.order.adapter.in.rest.generated.model.NoticePeriod._24_H);
        request.setInstitutionCode("BNKCO");

        var command = mapper.toCommand(request);

        assertThat(command.noticePeriod()).isEqualTo(NoticePeriod._24H);
        assertThat(command.legalEntityCode()).isEqualTo(new LegalEntityCode("LOC"));
    }

    @Test
    void toExecuteCommand_mapsFields() {
        var request = new ExecuteOrderRequest();
        request.setExecutedRate(3.5);
        UUID id = UUID.randomUUID();

        var command = mapper.toExecuteCommand(request, id, "trader-a");

        assertThat(command.orderId()).isEqualTo(id);
        assertThat(command.traderId()).isEqualTo(new TraderId("trader-a"));
        assertThat(command.executedRate()).isEqualByComparingTo(new BigDecimal("3.5"));
    }

    private static MoneyMarketOrder receivedTerm() {
        return MoneyMarketOrder.create(
                new ExternalOrderReference("PM-T-1"),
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
    }

    private static MoneyMarketOrder clientSideReceived() {
        MoneyMarketOrder order = receivedTerm();
        order.assignRoutingId(RoutingId.fromClientOrderId(order.getId()));
        return order;
    }

    private static MoneyMarketOrder clientSideIn(OrderStatus status) {
        MoneyMarketOrder received = clientSideReceived();
        return MoneyMarketOrder.reconstitute(
                received.getId(),
                received.getExternalOrderReference(),
                received.getLegalEntityCode(),
                received.getOrderType(),
                received.getOrderOperation(),
                received.getPortfolioNumber(),
                received.getCurrency(),
                received.getAmount(),
                received.getValueDate(),
                received.getMinimumRate(),
                received.getTenor(),
                null,
                null,
                received.getInstitutionCode(),
                received.getCounterparty(),
                status,
                null,
                null,
                null,
                null,
                null,
                received.getRoutingId(),
                null,
                null,
                NOW,
                NOW);
    }

    private static MoneyMarketOrder executedWithHandoff() {
        MoneyMarketOrder order = receivedTerm();
        order.assign(new TraderId("trader-a"), NOW);
        order.execute(
                new BigDecimal("3.55000000"),
                "BankCo",
                "HSBC-01",
                new DealingReference("DL-1"),
                new ContractNumber("CN-1"),
                new TraderId("trader-a"),
                NOW);
        order.markHandoffPending();
        return order;
    }
}
