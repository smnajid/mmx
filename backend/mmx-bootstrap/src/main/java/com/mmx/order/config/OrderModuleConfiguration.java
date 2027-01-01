package com.mmx.order.config;

import com.mmx.order.adapter.out.integration.SystemClock;
import com.mmx.order.adapter.out.integration.UuidReferenceGenerator;
import com.mmx.order.adapter.out.persistence.JpaAuditLogger;
import com.mmx.order.adapter.out.persistence.JpaOrderRepository;
import com.mmx.order.adapter.out.persistence.mapper.OrderPersistenceMapper;
import com.mmx.order.adapter.out.persistence.repository.SpringDataAuditLogRepository;
import com.mmx.order.adapter.out.persistence.repository.SpringDataOrderRepository;
import com.mmx.order.application.port.in.ClientOrderQueries;
import com.mmx.order.application.port.in.DeskOrderQueries;
import com.mmx.order.application.port.in.MarkOrderAccountedUseCase;
import com.mmx.order.application.port.in.UpdateAssignedOrderUseCase;
import com.mmx.order.application.port.out.*;
import com.mmx.order.application.service.AssignmentService;
import com.mmx.order.application.service.ExecuteOrderService;
import com.mmx.order.application.service.IntakeService;
import com.mmx.order.application.service.MarkOrderAccountedService;
import com.mmx.order.application.service.OrderLifecycleService;
import com.mmx.order.application.service.ClientOrderQueryService;
import com.mmx.order.application.service.DeskOrderQueryService;
import com.mmx.order.application.service.RemoteRoutedOrderIntake;
import com.mmx.order.application.service.RoutedOrderIntake;
import com.mmx.order.application.service.RoutedOrderOutcomePropagation;
import com.mmx.order.application.service.RoutedOrderOutcomePropagationService;
import com.mmx.order.application.service.UpdateOrderService;
import com.mmx.order.domain.model.HubLocality;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.policy.OrderAgainstInstitutionPolicy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
public class OrderModuleConfiguration {

    @Bean
    public OrderRepository orderRepository(SpringDataOrderRepository springDataOrderRepository,
                                            OrderPersistenceMapper mapper) {
        return new JpaOrderRepository(springDataOrderRepository, mapper);
    }

    @Bean
    public AuditLogger auditLogger(SpringDataAuditLogRepository springDataAuditLogRepository) {
        return new JpaAuditLogger(springDataAuditLogRepository);
    }

    @Bean
    public ReferenceGenerator referenceGenerator() {
        return new UuidReferenceGenerator();
    }

    @Bean
    public RoutedOrderOutcomePropagation routedOrderOutcomePropagation(
            OrderRepository orderRepository, ReferenceGenerator referenceGenerator) {
        return new RoutedOrderOutcomePropagationService(orderRepository, referenceGenerator);
    }

    @Bean
    public ExecuteOrderService executeOrderService(
            OrderRepository orderRepository,
            InstitutionRepository institutionRepository,
            OrderAgainstInstitutionPolicy orderAgainstInstitutionPolicy,
            ReferenceGenerator referenceGenerator,
            AuditLogger auditLogger,
            Clock clock,
            ExecutionHandoffOutbox executionHandoffOutbox,
            RoutedOrderOutcomePropagation routedOrderOutcomePropagation,
            RoutingOutcomeOutbox routingOutcomeOutbox,
            RoutedPairLocalityResolver routedPairLocalityResolver,
            ScopeContextProvider scopeContextProvider) {
        return new ExecuteOrderService(
                orderRepository,
                institutionRepository,
                orderAgainstInstitutionPolicy,
                referenceGenerator,
                auditLogger,
                clock,
                executionHandoffOutbox,
                routedOrderOutcomePropagation,
                routingOutcomeOutbox,
                routedPairLocalityResolver,
                scopeContextProvider);
    }

    /**
     * Application entry uses {@link TransactionalExecuteOrderUseCase} (component-scanned) so execute + outbox share one transaction.
     */

    @Bean
    public MarkOrderAccountedUseCase markOrderAccountedUseCase(
            OrderRepository orderRepository, AuditLogger auditLogger, Clock clock) {
        return new MarkOrderAccountedService(orderRepository, auditLogger, clock);
    }

    @Bean
    public Clock clock() {
        return new SystemClock();
    }

    /** For every deployment: the application decides where its transactions start and end. */
    @Bean
    public UnitOfWork unitOfWork(PlatformTransactionManager transactionManager) {
        return new TransactionTemplateUnitOfWork(new TransactionTemplate(transactionManager));
    }

    @Bean
    public RoutedOrderIntake routedOrderIntake(
            DelegatedGrantDirectory delegatedGrantDirectory,
            GlobalAccountDirectory globalAccountDirectory,
            InstitutionRepository institutionRepository,
            ClientEnablementRepository clientEnablementRepository,
            OrderRepository orderRepository,
            Clock clock) {
        return new RoutedOrderIntake(
                delegatedGrantDirectory,
                globalAccountDirectory,
                institutionRepository,
                clientEnablementRepository,
                orderRepository,
                clock);
    }

    @Bean
    public IntakeService intakeService(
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
            ObjectProvider<HubLocalityResolver> hubLocalityResolverProvider,
            ObjectProvider<RemoteRoutedOrderIntake> remoteRoutedOrderIntakeProvider) {
        return new IntakeService(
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
                hubLocalityResolverProvider.getIfAvailable(),
                remoteRoutedOrderIntakeProvider.getIfAvailable());
    }

    @Bean
    public DeskOrderQueries deskOrderQueries(OrderRepository orderRepository, Clock clock) {
        return new DeskOrderQueryService(orderRepository, clock);
    }

    @Bean
    public AssignmentService assignmentService(
            OrderRepository orderRepository,
            AuditLogger auditLogger,
            Clock clock,
            ScopeContextProvider scopeContextProvider) {
        return new AssignmentService(orderRepository, auditLogger, clock, scopeContextProvider);
    }

    @Bean
    public ClientOrderQueries clientOrderQueries(OrderRepository orderRepository) {
        return new ClientOrderQueryService(orderRepository);
    }

    @Bean
    public UpdateAssignedOrderUseCase updateAssignedOrderUseCase(
            OrderRepository orderRepository,
            ManagedCurrencyRepository managedCurrencyRepository,
            OpenPositionPort openPositionPort,
            AuditLogger auditLogger,
            Clock clock,
            ScopeContextProvider scopeContextProvider) {
        return new UpdateOrderService(
                orderRepository,
                managedCurrencyRepository,
                openPositionPort,
                auditLogger,
                clock,
                scopeContextProvider);
    }

    @Bean
    public OrderLifecycleService orderLifecycleService(
            OrderRepository orderRepository,
            AuditLogger auditLogger,
            Clock clock,
            RoutedOrderOutcomePropagation routedOrderOutcomePropagation,
            RoutingOutcomeOutbox routingOutcomeOutbox,
            RoutedPairLocalityResolver routedPairLocalityResolver,
            ScopeContextProvider scopeContextProvider) {
        return new OrderLifecycleService(
                orderRepository,
                auditLogger,
                clock,
                routedOrderOutcomePropagation,
                routingOutcomeOutbox,
                routedPairLocalityResolver,
                scopeContextProvider);
    }

    /**
     * V1 hub-pair locality: a hub-side pair is REMOTE when its originating LegalEntity belongs to a
     * foreign Organisation (e.g. CGD@CGEG on the LODH deployment) and LOCAL when it belongs to this
     * deployment's own Organisation (e.g. PAR@LODH). Derived from the legal-entity register — never
     * stored. An unregistered originating LegalEntity classifies REMOTE (fail toward the leg-B
     * mirror rather than a local pair-integrity throw).
     */
    @Bean
    public RoutedPairLocalityResolver routedPairLocalityResolver(
            LegalEntityRepository legalEntityRepository, OrganisationProperties organisationProperties) {
        return originatingCode ->
                legalEntityRepository
                        .findByCode(originatingCode)
                        .map(
                                entity ->
                                        entity.getOrganisationCode()
                                                .value()
                                                .equalsIgnoreCase(organisationProperties.code()))
                        .orElse(false)
                        ? HubLocality.LOCAL
                        : HubLocality.REMOTE;
    }

    /**
     * Application entry uses {@link TransactionalOrderLifecycleUseCase} (component-scanned) so cancel/reject +
     * client propagation share one transaction.
     */
}
