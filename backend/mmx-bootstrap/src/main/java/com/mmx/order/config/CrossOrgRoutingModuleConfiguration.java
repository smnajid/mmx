package com.mmx.order.config;

import com.mmx.order.adapter.in.rest.crossorg.PropertiesCrossOrgCredentialBinder;
import com.mmx.order.adapter.out.integration.ExternalIdentityGatewayAdapter;
import com.mmx.order.adapter.out.integration.LoggingOperationalSignalAdapter;
import com.mmx.order.adapter.out.integration.RemoteManagedCurrencyRepository;
import com.mmx.order.adapter.out.integration.RemoteDelegatedGrantRepository;
import com.mmx.order.adapter.out.integration.RemoteHubInstitutionCatalog;
import com.mmx.order.adapter.out.integration.RemoteOnCallRateRepository;
import com.mmx.order.adapter.out.integration.RemoteReferenceDataContext;
import com.mmx.order.adapter.out.integration.RemoteRoutingGatewayRestAdapter;
import com.mmx.order.adapter.out.integration.RemoteTermRateRepository;
import com.mmx.order.adapter.out.messaging.LegARequestOutboxAdapter;
import com.mmx.order.adapter.out.messaging.RoutingOutcomeDeadLetterRecoverer;
import com.mmx.order.adapter.out.messaging.RoutingOutcomeErrorHandlers;
import com.mmx.order.adapter.out.messaging.RoutingOutcomeOutboxAdapter;
import com.mmx.order.adapter.out.messaging.repository.SpringDataLegARequestOutboxRepository;
import com.mmx.order.adapter.out.persistence.JpaCrossOrgMembershipAdapter;
import com.mmx.order.adapter.out.persistence.JpaRoutedOrderDecisions;
import com.mmx.order.adapter.out.persistence.repository.SpringDataRoutedOrderDecisionRepository;
import com.mmx.order.application.port.in.AcceptRoutedHubOrderUseCase;
import com.mmx.order.application.port.in.ApplyRemoteOrderOutcomeUseCase;
import com.mmx.order.application.port.in.ListGrantedHubRatesUseCase;
import com.mmx.order.application.port.in.ResendLegAUseCase;
import com.mmx.order.application.port.out.AuditLogger;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.CrossOrgCredentialBinder;
import com.mmx.order.application.port.out.CrossOrgMembershipPort;
import com.mmx.order.application.port.out.DelegatedGrantRepository;
import com.mmx.order.application.port.out.ExternalIdentityGateway;
import com.mmx.order.application.port.out.HubLocalityResolver;
import com.mmx.order.application.port.out.ClientEnablementRepository;
import com.mmx.order.application.port.out.HubInstitutionCatalog;
import com.mmx.order.application.port.out.InstitutionRepository;
import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.LegalEntityRepository;
import com.mmx.order.application.port.out.ManagedCurrencyRepository;
import com.mmx.order.application.port.out.OnCallRateRepository;
import com.mmx.order.application.port.out.OperationalSignalPort;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.ReferenceGenerator;
import com.mmx.order.application.port.out.RemoteRoutingGateway;
import com.mmx.order.application.port.out.RemoteRoutingCircuitPolicy;
import com.mmx.order.application.port.out.RoutedOrderDecisions;
import com.mmx.order.application.port.out.RoutingOutcomeOutbox;
import com.mmx.order.application.port.out.TermRateRepository;
import com.mmx.order.application.port.out.UnitOfWork;
import com.mmx.order.application.service.AcceptRoutedHubOrderService;
import com.mmx.order.application.service.GrantedHubRatesService;
import com.mmx.order.application.service.ApplyRemoteOrderOutcomeService;
import com.mmx.order.application.service.LegAHandshake;
import com.mmx.order.application.service.RemoteRoutedOrderIntake;
import com.mmx.order.application.service.ResendLegAService;
import com.mmx.order.application.service.ResilientRemoteRoutingGateway;
import com.mmx.order.domain.model.HubLocality;
import com.mmx.order.domain.model.LegalEntityCode;

import java.time.Duration;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;

/**
 * Wires all cross-org routing ports/adapters. Beans are conditionally registered based on
 * {@code mmx.cross-org.role}:
 *
 * <ul>
 *   <li><strong>hub</strong> (LODH): leg-A inbound ({@link AcceptRoutedHubOrderUseCase}) and its one
 *       decision per routed order ({@link RoutedOrderDecisions}), leg-B outbox
 *       ({@link RoutingOutcomeOutbox}), credential binding ({@link CrossOrgCredentialBinder}),
 *       membership check ({@link CrossOrgMembershipPort}).
 *   <li><strong>client</strong> (CGEG): leg-A outbound ({@link RemoteRoutingGateway} with its
 *       circuit-breaker, the stored requests {@link LegARequestOutbox} and their resend
 *       {@link ResendLegAUseCase}), external identity ({@link ExternalIdentityGateway}), leg-B apply
 *       ({@link ApplyRemoteOrderOutcomeUseCase}), remote-backed reference-data adapters.
 * </ul>
 *
 * <p>When {@code role} is absent (local-only deployment), no cross-org beans are registered and
 * routing falls back to the existing synchronous in-process path.
 */
@Configuration
@EnableConfigurationProperties(CrossOrgRoutingProperties.class)
public class CrossOrgRoutingModuleConfiguration {

    /** Bean name of the leg-B listener's container factory; referenced by {@code RoutingOutcomeKafkaListener}. */
    public static final String ROUTING_OUTCOME_LISTENER_CONTAINER_FACTORY = "routingOutcomeKafkaListenerContainerFactory";

    // ─── Hub-side beans (LODH) ──────────────────────────────────────────────

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "hub")
    public LegalEntityCode hubLegalEntityCode(CrossOrgRoutingProperties props) {
        return new LegalEntityCode(props.hubLegalEntityCode());
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "hub")
    public CrossOrgMembershipPort crossOrgMembershipPort(
            LegalEntityRepository legalEntityRepository, LegalEntityCode hubLegalEntityCode) {
        return new JpaCrossOrgMembershipAdapter(legalEntityRepository, hubLegalEntityCode);
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "hub")
    public CrossOrgCredentialBinder crossOrgCredentialBinder(CrossOrgRoutingProperties props) {
        Map<String, String> creds =
                props.credentials() != null ? props.credentials() : Map.of();
        return new PropertiesCrossOrgCredentialBinder(creds);
    }

    // Unconditional: the routing-outcome outbox table exists on every deployment (V25) and the
    // order-lifecycle services take the port; on non-hub deployments no rows are ever scheduled.
    @Bean
    public java.time.Clock systemUTCClock() {
        // java.time.Clock for the leg-B outbox timestamps (distinct from the application-port
        // Clock bean in OrderModuleConfiguration, which this module also injects by its own type).
        return java.time.Clock.systemUTC();
    }

    @Bean
    public RoutingOutcomeOutbox routingOutcomeOutbox(
            com.mmx.order.adapter.out.messaging.repository.SpringDataRoutingOutcomeOutboxRepository
                    repo,
            java.time.Clock clock) {
        return new RoutingOutcomeOutboxAdapter(repo, clock);
    }

    /** A bean, not a plain object, so that its {@code MANDATORY} transaction rule applies. */
    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "hub")
    public RoutedOrderDecisions routedOrderDecisions(SpringDataRoutedOrderDecisionRepository repository) {
        return new JpaRoutedOrderDecisions(repository);
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "hub")
    public AcceptRoutedHubOrderUseCase acceptRoutedHubOrderUseCase(
            LegalEntityCode hubLegalEntityCode,
            CrossOrgMembershipPort membershipPort,
            DelegatedGrantRepository delegatedGrantRepository,
            InstitutionRepository institutionRepository,
            OrderRepository orderRepository,
            RoutedOrderDecisions routedOrderDecisions,
            RoutingOutcomeOutbox routingOutcomeOutbox,
            Clock clock) {
        return new TransactionalAcceptRoutedHubOrderUseCase(new AcceptRoutedHubOrderService(
                hubLegalEntityCode,
                membershipPort,
                delegatedGrantRepository,
                institutionRepository,
                orderRepository,
                routedOrderDecisions,
                routingOutcomeOutbox,
                clock));
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "hub")
    public ListGrantedHubRatesUseCase listGrantedHubRatesUseCase(
            DelegatedGrantRepository delegatedGrantRepository,
            TermRateRepository termRateRepository,
            OnCallRateRepository onCallRateRepository) {
        return new GrantedHubRatesService(delegatedGrantRepository, termRateRepository, onCallRateRepository);
    }

    // ─── Client-side beans (CGEG) ───────────────────────────────────────────

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "client")
    public HubLocalityResolver hubLocalityResolver() {
        return clientCode -> HubLocality.REMOTE;
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "client")
    public ApplyRemoteOrderOutcomeUseCase applyRemoteOrderOutcomeUseCase(
            OrderRepository orderRepository,
            ReferenceGenerator referenceGenerator,
            UnitOfWork unitOfWork,
            OperationalSignalPort operationalSignalPort) {
        return new ApplyRemoteOrderOutcomeService(
                orderRepository, referenceGenerator, unitOfWork, operationalSignalPort);
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "client")
    public OperationalSignalPort operationalSignalPort() {
        return new LoggingOperationalSignalAdapter();
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "client")
    public RemoteRoutingCircuitPolicy remoteRoutingCircuitPolicy(CrossOrgRoutingProperties props) {
        var circuit = props.circuit();
        return new RemoteRoutingCircuitPolicy(
                circuit.failureThreshold(), Duration.ofMillis(circuit.recoveryDurationMs()));
    }

    @Bean(name = "remoteRoutingGateway")
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "client")
    public RemoteRoutingGateway remoteRoutingGateway(
            CrossOrgRoutingProperties props,
            Clock clock,
            OperationalSignalPort signalPort,
            RemoteRoutingCircuitPolicy circuitPolicy) {
        var endpoint = props.remoteRoutingGateway();
        var restAdapter =
                new RemoteRoutingGatewayRestAdapter(endpoint.baseUrl(), endpoint.credentialKey());
        return new ResilientRemoteRoutingGateway(restAdapter, clock, signalPort, circuitPolicy);
    }

    /** A bean, not a plain object, so that its {@code MANDATORY} transaction rules apply. */
    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "client")
    public LegARequestOutbox legARequestOutbox(
            SpringDataLegARequestOutboxRepository repository,
            @Value("${mmx.leg-a.outbox.initial-backoff-ms:15000}") long initialBackoffMs,
            @Value("${mmx.leg-a.outbox.max-backoff-ms:60000}") long maxBackoffMs) {
        return new LegARequestOutboxAdapter(
                repository, Duration.ofMillis(initialBackoffMs), Duration.ofMillis(maxBackoffMs));
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "client")
    public LegAHandshake legAHandshake(
            RemoteRoutingGateway remoteRoutingGateway,
            OrderRepository orderRepository,
            LegARequestOutbox legARequestOutbox,
            UnitOfWork unitOfWork,
            AuditLogger auditLogger,
            Clock clock) {
        return new LegAHandshake(
                remoteRoutingGateway, orderRepository, legARequestOutbox, unitOfWork, auditLogger, clock);
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "client")
    public ResendLegAUseCase resendLegAUseCase(
            LegARequestOutbox legARequestOutbox,
            OrderRepository orderRepository,
            LegAHandshake legAHandshake,
            UnitOfWork unitOfWork,
            Clock clock) {
        return new ResendLegAService(legARequestOutbox, orderRepository, legAHandshake, unitOfWork, clock);
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "client")
    public ExternalIdentityGateway externalIdentityGateway(CrossOrgRoutingProperties props) {
        return new ExternalIdentityGatewayAdapter(props.externalIdentity().baseUrl());
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "client")
    public RemoteRoutedOrderIntake remoteRoutedOrderIntake(
            ExternalIdentityGateway externalIdentityGateway,
            InstitutionRepository institutionRepository,
            ClientEnablementRepository clientEnablementRepository,
            OrderRepository orderRepository,
            LegARequestOutbox legARequestOutbox,
            LegAHandshake legAHandshake,
            UnitOfWork unitOfWork,
            AuditLogger auditLogger,
            Clock clock) {
        return new RemoteRoutedOrderIntake(
                externalIdentityGateway,
                institutionRepository,
                clientEnablementRepository,
                orderRepository,
                legARequestOutbox,
                legAHandshake,
                unitOfWork,
                auditLogger,
                clock);
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "role", havingValue = "client")
    public com.mmx.order.adapter.out.messaging.RoutingOutcomeV1Consumer routingOutcomeV1Consumer(
            ApplyRemoteOrderOutcomeUseCase applyRemoteOrderOutcomeUseCase,
            CrossOrgRoutingProperties props) {
        java.util.Set<String> ownLes =
                props.ownLegalEntityCodes() != null ? props.ownLegalEntityCodes() : java.util.Set.of();
        return new com.mmx.order.adapter.out.messaging.RoutingOutcomeV1Consumer(
                applyRemoteOrderOutcomeUseCase, ownLes);
    }

    /**
     * Listener container factory dedicated to the leg-B listener (selected by its {@code containerFactory}
     * attribute, so the failure policy does not leak to other listeners). Built on Spring Boot's
     * auto-configured {@code ConsumerFactory} so the Kafka client metrics binding is kept. Without its own
     * error handler Spring Kafka's default would skip a failing record after 10 zero-delay attempts.
     */
    @Bean(name = ROUTING_OUTCOME_LISTENER_CONTAINER_FACTORY)
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "consumer-enabled", havingValue = "true")
    public ConcurrentKafkaListenerContainerFactory<Object, Object> routingOutcomeKafkaListenerContainerFactory(
            ConsumerFactory<Object, Object> consumerFactory,
            KafkaTemplate<String, String> kafkaTemplate,
            CrossOrgRoutingProperties props,
            java.time.Clock clock) {
        if (props.deadLetterTopic() == null || props.deadLetterTopic().isBlank()) {
            throw new IllegalStateException(
                    "mmx.cross-org.dead-letter-topic must be set when mmx.cross-org.consumer-enabled=true, "
                            + "e.g. mmx.routed-order-outcome.<hubOrgCode>.dlq.<consumerOrgCode>");
        }
        RoutingOutcomeDeadLetterRecoverer recoverer = new RoutingOutcomeDeadLetterRecoverer(
                kafkaTemplate, props.deadLetterTopic(), props.consumerMaxAttempts(), clock);
        ConcurrentKafkaListenerContainerFactory<Object, Object> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(RoutingOutcomeErrorHandlers.create(recoverer, props.consumerMaxAttempts()));
        return factory;
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "consumer-enabled", havingValue = "true")
    public com.mmx.order.messaging.RoutingOutcomeKafkaListener routingOutcomeKafkaListener(
            com.mmx.order.adapter.out.messaging.RoutingOutcomeV1Consumer consumer) {
        return new com.mmx.order.messaging.RoutingOutcomeKafkaListener(consumer);
    }

    // ─── Remote-backed reference-data adapters (CGEG, opt-in) ───────────────

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "reference-data-remote", havingValue = "true")
    public RemoteReferenceDataContext remoteReferenceDataContext(
            CrossOrgRoutingProperties props) {
        var endpoint = props.remoteRoutingGateway();
        return new RemoteReferenceDataContext(endpoint.baseUrl(), endpoint.credentialKey());
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "reference-data-remote", havingValue = "true")
    @org.springframework.context.annotation.Primary
    public ManagedCurrencyRepository remoteManagedCurrencyRepository(
            RemoteReferenceDataContext ctx) {
        return new RemoteManagedCurrencyRepository(ctx);
    }

    /**
     * The remote client's hub-native institution catalog is a live read of the hub (display names for the
     * granted list and onboarding). Its {@link InstitutionRepository} stays the local JPA one: the client
     * stores its own onboarded institutions (design D7, ADR 0008).
     */
    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "reference-data-remote", havingValue = "true")
    @org.springframework.context.annotation.Primary
    public HubInstitutionCatalog remoteHubInstitutionCatalog(RemoteReferenceDataContext ctx) {
        return new RemoteHubInstitutionCatalog(ctx);
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "reference-data-remote", havingValue = "true")
    @org.springframework.context.annotation.Primary
    public TermRateRepository remoteTermRateRepository(RemoteReferenceDataContext ctx) {
        return new RemoteTermRateRepository(ctx);
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "reference-data-remote", havingValue = "true")
    @org.springframework.context.annotation.Primary
    public OnCallRateRepository remoteOnCallRateRepository(RemoteReferenceDataContext ctx) {
        return new RemoteOnCallRateRepository(ctx);
    }

    @Bean
    @ConditionalOnProperty(prefix = "mmx.cross-org", name = "reference-data-remote", havingValue = "true")
    @org.springframework.context.annotation.Primary
    public DelegatedGrantRepository remoteDelegatedGrantRepository(RemoteReferenceDataContext ctx) {
        return new RemoteDelegatedGrantRepository(ctx);
    }
}
