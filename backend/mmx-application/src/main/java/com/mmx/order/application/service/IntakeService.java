package com.mmx.order.application.service;

import com.mmx.order.application.command.ReceiveOrderCommand;
import com.mmx.order.application.port.in.IntakeUseCase;
import com.mmx.order.application.port.out.AuditLogger;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.HubLocalityResolver;
import com.mmx.order.application.port.out.InstitutionRepository;
import com.mmx.order.application.port.out.LegalEntityRepository;
import com.mmx.order.application.port.out.ManagedCurrencyRepository;
import com.mmx.order.application.port.out.OpenPositionPort;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.OrganisationRepository;
import com.mmx.order.application.port.out.UnitOfWork;
import com.mmx.order.domain.exception.DuplicateClientOrderException;
import com.mmx.order.domain.exception.InvalidOrderException;
import com.mmx.order.domain.model.HubLocality;
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.Institution;
import com.mmx.order.domain.model.LegalEntity;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OpenContractPosition;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.policy.OrderAgainstCurrencyPolicy;
import com.mmx.order.domain.policy.OrderAgainstInstitutionPolicy;

import java.util.Optional;

/**
 * Portfolio Management order intake. Native and same-deployment routed intake run in one {@link UnitOfWork}.
 * For a TradingClient whose hub is in another deployment, {@link RemoteRoutedOrderIntake} opens its own short
 * units of work around the remote calls, so nothing wraps this path.
 */
public final class IntakeService implements IntakeUseCase {

    static final String AUDIT_ACTOR_SYSTEM = "PORTFOLIO_MANAGEMENT";
    static final String EVENT_ORDER_RECEIVED = "ORDER_RECEIVED";
    static final String EVENT_ORDER_ROUTED = "ORDER_ROUTED";
    static final String EVENT_ORDER_ROUTING_REJECTED = "ORDER_ROUTING_REJECTED";
    static final String EVENT_DUPLICATE_RECEIVE_IGNORED = "DUPLICATE_RECEIVE_IGNORED";

    private final OrderRepository orderRepository;
    private final ManagedCurrencyRepository managedCurrencyRepository;
    private final InstitutionRepository institutionRepository;
    private final OpenPositionPort openPositionPort;
    private final OrganisationRepository organisationRepository;
    private final LegalEntityRepository legalEntityRepository;
    private final OrganisationCode portfolioManagementOrganisation;
    private final OrderAgainstCurrencyPolicy currencyPolicy;
    private final OrderAgainstInstitutionPolicy institutionPolicy;
    private final RoutedOrderIntake routedOrderIntake;
    private final AuditLogger auditLogger;
    private final Clock clock;
    private final UnitOfWork unitOfWork;
    private final HubLocalityResolver hubLocalityResolver;
    private final RemoteRoutedOrderIntake remoteRoutedOrderIntake;

    public IntakeService(
            OrderRepository orderRepository,
            ManagedCurrencyRepository managedCurrencyRepository,
            InstitutionRepository institutionRepository,
            OpenPositionPort openPositionPort,
            OrganisationRepository organisationRepository,
            LegalEntityRepository legalEntityRepository,
            OrganisationCode portfolioManagementOrganisation,
            RoutedOrderIntake routedOrderIntake,
            AuditLogger auditLogger,
            Clock clock,
            UnitOfWork unitOfWork) {
        this(
                orderRepository,
                managedCurrencyRepository,
                institutionRepository,
                openPositionPort,
                organisationRepository,
                legalEntityRepository,
                portfolioManagementOrganisation,
                routedOrderIntake,
                auditLogger,
                clock,
                unitOfWork,
                null,
                null);
    }

    public IntakeService(
            OrderRepository orderRepository,
            ManagedCurrencyRepository managedCurrencyRepository,
            InstitutionRepository institutionRepository,
            OpenPositionPort openPositionPort,
            OrganisationRepository organisationRepository,
            LegalEntityRepository legalEntityRepository,
            OrganisationCode portfolioManagementOrganisation,
            RoutedOrderIntake routedOrderIntake,
            AuditLogger auditLogger,
            Clock clock,
            UnitOfWork unitOfWork,
            HubLocalityResolver hubLocalityResolver,
            RemoteRoutedOrderIntake remoteRoutedOrderIntake) {
        this.orderRepository = orderRepository;
        this.managedCurrencyRepository = managedCurrencyRepository;
        this.institutionRepository = institutionRepository;
        this.openPositionPort = openPositionPort;
        this.organisationRepository = organisationRepository;
        this.legalEntityRepository = legalEntityRepository;
        this.portfolioManagementOrganisation = portfolioManagementOrganisation;
        this.currencyPolicy = new OrderAgainstCurrencyPolicy();
        this.institutionPolicy = new OrderAgainstInstitutionPolicy();
        this.routedOrderIntake = routedOrderIntake;
        this.auditLogger = auditLogger;
        this.clock = clock;
        this.unitOfWork = unitOfWork;
        this.hubLocalityResolver = hubLocalityResolver;
        this.remoteRoutedOrderIntake = remoteRoutedOrderIntake;
    }

    @Override
    public Result receive(ReceiveOrderCommand command) {
        LegalEntity entity = resolveLegalEntityForIntake(command.legalEntityCode());
        if (entity.isTradingClient() && isRemoteHub(entity)) {
            return receiveRoutedRemote(command, entity);
        }
        return unitOfWork.execute(() -> receiveLocally(command, entity));
    }

    private Result receiveLocally(ReceiveOrderCommand command, LegalEntity entity) {
        return answerDuplicate(command)
                .orElseGet(() -> entity.isTradingClient() ? receiveRouted(command, entity) : receiveHub(command));
    }

    private Optional<Result> answerDuplicate(ReceiveOrderCommand command) {
        return orderRepository
                .findByLegalEntityAndExternalReference(
                        command.legalEntityCode(), command.externalOrderReference())
                .map(existing -> {
                    auditLogger.log(
                            existing.getId(), EVENT_DUPLICATE_RECEIVE_IGNORED, AUDIT_ACTOR_SYSTEM, clock.now());
                    return new Result(existing.getId(), existing.getStatus(), false);
                });
    }

    private Result receiveHub(ReceiveOrderCommand command) {
        Institution institution = resolveInstitution(command.institutionCode(), command.legalEntityCode());
        validateLifecycleInstitutionMatchesContract(command, institution.getInstitutionCode());
        institutionPolicy.validateExecute(
                institution.getInstitutionCode(),
                Optional.of(institution),
                command.orderOperation(),
                command.orderType());
        validateCurrency(command);

        MoneyMarketOrder created =
                MoneyMarketOrder.create(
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
                        institution.getInstitutionCode(),
                        institution.getDisplayName(),
                        clock.today());

        MoneyMarketOrder saved = orderRepository.save(created);
        auditLogger.log(saved.getId(), EVENT_ORDER_RECEIVED, AUDIT_ACTOR_SYSTEM, clock.now());
        return new Result(saved.getId(), saved.getStatus(), true);
    }

    private Result receiveRouted(ReceiveOrderCommand command, LegalEntity clientEntity) {
        Optional<Institution> onboarded =
                routedOrderIntake.findOnboarded(command.institutionCode(), clientEntity.getCode());
        if (onboarded.isPresent()) {
            validateLifecycleInstitutionMatchesContract(command, onboarded.get().getInstitutionCode());
        }
        validateCurrency(command);

        Result result = routedOrderIntake.completeIntake(command, onboarded, clientEntity);
        if (result.newlyCreated()) {
            if (result.status() == OrderStatus.ROUTED) {
                auditLogger.log(result.orderId(), EVENT_ORDER_ROUTED, AUDIT_ACTOR_SYSTEM, clock.now());
            } else if (result.status() == OrderStatus.REJECTED) {
                auditLogger.log(
                        result.orderId(), EVENT_ORDER_ROUTING_REJECTED, AUDIT_ACTOR_SYSTEM, clock.now());
            }
        }
        return result;
    }

    private boolean isRemoteHub(LegalEntity clientEntity) {
        if (hubLocalityResolver == null || remoteRoutedOrderIntake == null) {
            return false;
        }
        LegalEntityCode clientCode = clientEntity.getCode();
        HubLocality locality = hubLocalityResolver.resolveForClient(clientCode);
        return locality != null && locality.isRemote();
    }

    /**
     * Audit of a routed or refused remote order belongs to the step that made it so. Two submissions can both
     * pass the duplicate check; the one that loses the race to be saved is answered as a duplicate.
     */
    private Result receiveRoutedRemote(ReceiveOrderCommand command, LegalEntity clientEntity) {
        Optional<Result> duplicate = answerDuplicate(command);
        if (duplicate.isPresent()) {
            return duplicate.get();
        }
        // The routed path never bypasses the lifecycle rule: the client stores its executed Subscriptions under
        // its own onboarded institution code, and the hub cannot check them.
        validateLifecycleInstitutionMatchesContract(command, command.institutionCode());
        try {
            return remoteRoutedOrderIntake.completeIntake(command, clientEntity);
        } catch (DuplicateClientOrderException lostRace) {
            return answerDuplicate(command).orElseThrow(() -> lostRace);
        }
    }

    private LegalEntity resolveLegalEntityForIntake(LegalEntityCode legalEntityCode) {
        if (legalEntityCode == null) {
            throw new InvalidOrderException("legalEntityCode is required");
        }
        organisationRepository
                .findByCode(portfolioManagementOrganisation)
                .orElseThrow(
                        () ->
                                new InvalidOrderException(
                                        "Portfolio Management Organisation is not configured"));
        LegalEntity entity =
                legalEntityRepository
                        .findByCode(legalEntityCode)
                        .orElseThrow(
                                () -> new InvalidOrderException("Unknown legalEntityCode: " + legalEntityCode));
        if (!legalEntityRepository.belongsToOrganisation(legalEntityCode, portfolioManagementOrganisation)) {
            throw new InvalidOrderException(
                    "legalEntityCode is not a LegalEntity of the Portfolio Management Organisation");
        }
        return entity;
    }

    /** A TradingHub order references one of that hub's own native institutions. */
    private Institution resolveInstitution(String institutionCode, LegalEntityCode hubCode) {
        if (institutionCode == null || institutionCode.isBlank()) {
            throw new InvalidOrderException("institutionCode is required");
        }
        return institutionRepository
                .findByInstitutionCode(institutionCode)
                .filter(i -> !i.isOnboarded() && hubCode.equals(i.getOwningLegalEntityCode()))
                .orElseThrow(() -> new InvalidOrderException("Institution not found: " + institutionCode));
    }

    private void validateLifecycleInstitutionMatchesContract(
            ReceiveOrderCommand command, String submittedInstitutionCode) {
        if (command.sourceContractNumber() == null) {
            return;
        }
        if (command.orderOperation() != OrderOperation.INCREASE
                && command.orderOperation() != OrderOperation.DECREASE
                && command.orderOperation() != OrderOperation.REDEMPTION) {
            return;
        }

        var contractInfo =
                orderRepository.findExecutedSubscriptionByContractNumber(
                        command.sourceContractNumber().value());
        if (contractInfo.isEmpty()) {
            throw new InvalidOrderException(
                    "No executed OnCall Subscription found for source contract number: "
                            + command.sourceContractNumber().value());
        }
        String contractInstitutionCode = contractInfo.get().institutionCode();
        if (!contractInstitutionCode.equals(submittedInstitutionCode)) {
            throw new InvalidOrderException(
                    "institutionCode must match the source contract institution ("
                            + contractInstitutionCode
                            + ")");
        }
    }

    private void validateCurrency(ReceiveOrderCommand command) {
        var currencyOpt = managedCurrencyRepository.findByCode(command.currency());
        Optional<OpenContractPosition> openPosition =
                command.orderOperation() == OrderOperation.DECREASE && command.sourceContractNumber() != null
                        ? openPositionPort.findOpenByContractNumber(command.sourceContractNumber())
                        : Optional.empty();
        currencyPolicy.validateReceive(
                currencyOpt,
                command.currency(),
                command.orderType(),
                command.orderOperation(),
                command.amount(),
                command.tenor(),
                command.noticePeriod(),
                openPosition);
    }

    private static ContractNumber intakeSourceContractNumber(ReceiveOrderCommand command) {
        if (command.orderOperation() == OrderOperation.SUBSCRIPTION) {
            return null;
        }
        return command.sourceContractNumber();
    }
}
