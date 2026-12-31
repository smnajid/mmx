package com.mmx.order.application.service;

import com.mmx.order.application.command.ReceiveOrderCommand;
import com.mmx.order.application.port.in.IntakeUseCase;
import com.mmx.order.application.port.out.AuditLogger;
import com.mmx.order.application.port.out.ClientEnablementRepository;
import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.UnitOfWork;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.ExternalIdentityGateway;
import com.mmx.order.application.port.out.InstitutionRepository;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.domain.exception.OrderNotFoundException;
import com.mmx.order.domain.model.ClientEnablement;
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.Institution;
import com.mmx.order.domain.model.LegalEntity;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.TradingClientRole;
import com.mmx.order.domain.policy.NewBusinessPolicy;
import com.mmx.order.domain.policy.OrderAgainstInstitutionPolicy;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Client-deployment (e.g. CGEG) leg-A outbound orchestration for a remote routed order.
 *
 * <p>The client first validates what it owns, rejecting synchronously as a routing failure with no leg-A
 * send: the institution must be one of its own onboarded institutions, it must hold the counterparty
 * account for the OrderType, and for a Subscription or Increase the institution must be open to new
 * business and the tenor/notice period within the client enablement. (The hub's leg-A grant check is the
 * one true validation of the grant, which completes the effective enablement, grant ∩ client enablement.)
 *
 * <p>It then resolves the hub-side {@code portfolioNumber} via {@link ExternalIdentityGateway} and commits
 * the client-side order as {@code RECEIVED}, with its routing id, together with the
 * {@link RemoteRoutingRequest} to send. Only after that commit does {@link LegAHandshake} send the request
 * once and apply the answer; without an answer the stored request is resent. Neither remote call runs
 * inside a unit of work, and the result carries the status the order holds afterwards, which leg B may
 * have set during the call.
 */
public final class RemoteRoutedOrderIntake {

    private final ExternalIdentityGateway externalIdentityGateway;
    private final InstitutionRepository institutionRepository;
    private final ClientEnablementRepository clientEnablementRepository;
    private final OrderRepository orderRepository;
    private final LegARequestOutbox legARequestOutbox;
    private final LegAHandshake legAHandshake;
    private final UnitOfWork unitOfWork;
    private final AuditLogger auditLogger;
    private final Clock clock;

    public RemoteRoutedOrderIntake(
            ExternalIdentityGateway externalIdentityGateway,
            InstitutionRepository institutionRepository,
            ClientEnablementRepository clientEnablementRepository,
            OrderRepository orderRepository,
            LegARequestOutbox legARequestOutbox,
            LegAHandshake legAHandshake,
            UnitOfWork unitOfWork,
            AuditLogger auditLogger,
            Clock clock) {
        this.externalIdentityGateway = Objects.requireNonNull(externalIdentityGateway);
        this.institutionRepository = Objects.requireNonNull(institutionRepository);
        this.clientEnablementRepository = Objects.requireNonNull(clientEnablementRepository);
        this.orderRepository = Objects.requireNonNull(orderRepository);
        this.legARequestOutbox = Objects.requireNonNull(legARequestOutbox);
        this.legAHandshake = Objects.requireNonNull(legAHandshake);
        this.unitOfWork = Objects.requireNonNull(unitOfWork);
        this.auditLogger = Objects.requireNonNull(auditLogger);
        this.clock = Objects.requireNonNull(clock);
    }

    public IntakeUseCase.Result completeIntake(ReceiveOrderCommand command, LegalEntity clientEntity) {
        Objects.requireNonNull(command, "command must not be null");
        Objects.requireNonNull(clientEntity, "clientEntity must not be null");
        LegalEntityCode hubCode = ((TradingClientRole) clientEntity.getRole()).connectedHubCode();

        Optional<Institution> onboardedOpt =
                Optional.ofNullable(command.institutionCode())
                        .flatMap(institutionRepository::findByInstitutionCode)
                        .filter(Institution::isOnboarded)
                        .filter(i -> clientEntity.getCode().equals(i.getOwningLegalEntityCode()));
        if (onboardedOpt.isEmpty()) {
            return rejectAtIntake(
                    createClientOrder(command, command.institutionCode(), command.institutionCode()),
                    RoutedOrderIntake.ROUTING_FAILURE + "institution " + command.institutionCode()
                            + " is not onboarded by " + clientEntity.getCode());
        }
        Institution onboarded = onboardedOpt.get();
        MoneyMarketOrder clientOrder =
                createClientOrder(command, onboarded.getInstitutionCode(), onboarded.getDisplayName());
        Optional<String> refusal = refuseOnClientSide(command, onboarded);
        if (refusal.isPresent()) {
            return rejectAtIntake(clientOrder, RoutedOrderIntake.ROUTING_FAILURE + refusal.get());
        }
        String clientCounterpartyAccount =
                onboarded.getCounterpartyAccounts().accountFor(command.orderType()).orElseThrow();

        RoutingId routingId = RoutingId.fromClientOrderId(clientOrder.getId());
        Optional<PortfolioNumber> resolvedAccount =
                externalIdentityGateway.resolveHubSidePortfolioNumber(
                        command.legalEntityCode(), command.portfolioNumber(), hubCode);
        if (resolvedAccount.isEmpty()) {
            return rejectAtIntake(
                    clientOrder,
                    "External identity gateway could not resolve hub-side account for ("
                            + command.legalEntityCode() + ", "
                            + command.portfolioNumber() + ", " + hubCode + ")");
        }

        RemoteRoutingRequest request =
                new RemoteRoutingRequest(
                        command.legalEntityCode(),
                        routingId,
                        resolvedAccount.get(),
                        onboarded.getHubLink().orElseThrow().hubInstitutionCode(),
                        command.externalOrderReference(),
                        command.currency(),
                        command.amount(),
                        command.valueDate(),
                        command.orderType(),
                        command.orderOperation(),
                        command.tenor(),
                        command.noticePeriod(),
                        command.minimumRate(),
                        command.sourceContractNumber(),
                        clientCounterpartyAccount);

        // The routing id is committed before leg A is sent, so a leg-B outcome finds the order from the first
        // moment (silence is never terminal).
        clientOrder.assignRoutingId(routingId);
        UUID clientOrderId = unitOfWork.execute(() -> {
            MoneyMarketOrder saved = orderRepository.saveNewClientOrder(clientOrder);
            legARequestOutbox.schedule(saved.getId(), request, clock.now());
            return saved.getId();
        });

        legAHandshake.attempt(clientOrderId, request);

        OrderStatus status = orderRepository
                .findById(clientOrderId)
                .orElseThrow(() -> new OrderNotFoundException(clientOrderId))
                .getStatus();
        return new IntakeUseCase.Result(clientOrderId, status, true);
    }

    /** The client-owned facts: counterparty account, and for new business, open state and client enablement. */
    private Optional<String> refuseOnClientSide(ReceiveOrderCommand command, Institution onboarded) {
        Optional<String> refusal =
                OrderAgainstInstitutionPolicy.refusal(onboarded, command.orderOperation(), command.orderType());
        if (refusal.isPresent()) {
            return refusal;
        }
        if (NewBusinessPolicy.addsExposure(command.orderOperation()) && !isClientEnabled(command, onboarded)) {
            return Optional.of("client enablement does not include this " + command.orderType() + " term for "
                    + command.currency() + "; it is not enabled on " + onboarded.getInstitutionCode());
        }
        return Optional.empty();
    }

    private boolean isClientEnabled(ReceiveOrderCommand command, Institution onboarded) {
        ClientEnablement enablement = clientEnablementRepository.find(onboarded.getInstitutionCode(), command.currency());
        return switch (command.orderType()) {
            case TERM -> command.tenor() != null && enablement.tenors().contains(command.tenor());
            case ON_CALL -> command.noticePeriod() != null && enablement.noticePeriods().contains(command.noticePeriod());
        };
    }

    private MoneyMarketOrder createClientOrder(ReceiveOrderCommand command, String institutionCode, String counterparty) {
        return MoneyMarketOrder.create(
                command.externalOrderReference(),
                command.legalEntityCode(),
                command.orderType(),
                command.orderOperation(),
                command.portfolioNumber(),
                command.currency(),
                command.amount(),
                command.valueDate(),
                command.minimumRate(),
                command.tenor(),
                command.noticePeriod(),
                intakeSourceContractNumber(command),
                institutionCode,
                counterparty,
                clock.today());
    }

    /** A refusal the client decides alone: no request is stored, so none is ever sent. */
    private IntakeUseCase.Result rejectAtIntake(MoneyMarketOrder clientOrder, String reason) {
        clientOrder.rejectAsRoutingFailure(reason, clock.now());
        return unitOfWork.execute(() -> {
            MoneyMarketOrder saved = orderRepository.saveNewClientOrder(clientOrder);
            auditLogger.log(
                    saved.getId(),
                    IntakeService.EVENT_ORDER_ROUTING_REJECTED,
                    IntakeService.AUDIT_ACTOR_SYSTEM,
                    clock.now());
            return new IntakeUseCase.Result(saved.getId(), saved.getStatus(), true);
        });
    }

    private static ContractNumber intakeSourceContractNumber(ReceiveOrderCommand command) {
        if (command.orderOperation() == OrderOperation.SUBSCRIPTION) {
            return null;
        }
        return command.sourceContractNumber();
    }
}
