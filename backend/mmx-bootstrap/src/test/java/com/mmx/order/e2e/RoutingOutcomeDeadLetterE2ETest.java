package com.mmx.order.e2e;

import com.mmx.order.MmxApplication;
import com.mmx.order.application.command.ReceiveOrderCommand;
import com.mmx.order.application.port.in.IntakeUseCase;
import com.mmx.order.application.port.out.AuditLogger;
import com.mmx.order.application.port.out.ClientEnablementRepository;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.InstitutionRepository;
import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.RemoteRoutingTransientFailureException;
import com.mmx.order.application.port.out.UnitOfWork;
import com.mmx.order.application.service.LegAHandshake;
import com.mmx.order.application.service.RemoteRoutedOrderIntake;
import com.mmx.order.domain.model.ClientEnablement;
import com.mmx.order.domain.model.CounterpartyAccounts;
import com.mmx.order.domain.model.HubInstitutionLink;
import com.mmx.order.domain.model.Institution;
import com.mmx.order.domain.model.LegalEntity;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import com.mmx.order.support.SharedKafkaTestBroker;
import com.mmx.order.support.SharedPostgresTestBase;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * Leg-B consumer failure handling on a real client-role deployment (CGEG) with real Kafka and Postgres
 * (spec {@code order-routing}: "Leg-B outcome failures are classified, quarantined or retried";
 * {@code back-office-outbound-messaging}: dead-letter channel).
 *
 * <p>The client context does not activate {@code rest-test} (its seeders assume a hub) and keeps every
 * outbox relay off (CLAUDE.md gotcha: relay polls race Flyway's clean+migrate). The hub is simulated by a
 * plain producer on a per-run outcome topic. One partition, so a record that is not skipped would block
 * the ones behind it; the last case proves the consumer advanced.
 */
@Tag("e2e")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RoutingOutcomeDeadLetterE2ETest {

    private static final String RUN = Long.toString(System.nanoTime());
    private static final String OUTCOME_TOPIC = "mmx.routed-order-outcome.E2E" + RUN;
    private static final String DEAD_LETTER_TOPIC = OUTCOME_TOPIC + ".dlq.CGEG";
    private static final String GROUP = "e2e-dlq-" + RUN;
    private static final String OWN_LE = "CGD";

    private static ConfigurableApplicationContext cgeg;
    private static KafkaProducer<String, String> producer;
    private static KafkaConsumer<String, String> deadLetterReader;
    private static final List<ConsumerRecord<String, String>> deadLetters = new ArrayList<>();

    @BeforeAll
    static void startClientDeployment() throws Exception {
        String bootstrap = SharedKafkaTestBroker.bootstrapServers();
        try (AdminClient admin = AdminClient.create(Map.<String, Object>of("bootstrap.servers", bootstrap))) {
            admin.createTopics(List.of(new NewTopic(OUTCOME_TOPIC, 1, (short) 1), new NewTopic(DEAD_LETTER_TOPIC, 1, (short) 1)))
                    .all().get();
        }

        PostgreSQLContainer<?> pg = SharedPostgresTestBase.postgres();
        String database = "e2e_dlq_" + RUN;
        try (Connection connection = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }

        List<String> properties = List.of(
                "server.port=0",
                "spring.jmx.enabled=false",
                "spring.datasource.url=jdbc:postgresql://" + pg.getHost() + ":"
                        + pg.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/" + database,
                "spring.datasource.username=" + pg.getUsername(),
                "spring.datasource.password=" + pg.getPassword(),
                "spring.kafka.bootstrap-servers=" + bootstrap,
                // Only leg B is under test: every outbox relay stays off.
                "mmx.backoffice.outbox.relay-enabled=false",
                "mmx.oncall.outbox.relay-enabled=false",
                "mmx.institution.outbox.relay-enabled=false",
                "mmx.routing-outcome.outbox.relay-enabled=false",
                // The silent-leg-A case below leaves a pending request; nothing may resend it.
                "mmx.leg-a.outbox.relay-enabled=false",
                "mmx.organisation.code=CGEG",
                "mmx.backoffice.kafka.topic=mmx.order.executed.E2E-DLQ" + RUN,
                "mmx.cross-org.role=client",
                "mmx.cross-org.own-legal-entity-codes=" + OWN_LE,
                // Leg A is not exercised; the client beans still need endpoints and a circuit policy to exist.
                "mmx.cross-org.remote-routing-gateway.base-url=http://localhost:1",
                "mmx.cross-org.remote-routing-gateway.credential-key=unused",
                "mmx.cross-org.external-identity.base-url=http://localhost:1",
                "mmx.cross-org.circuit.failure-threshold=5",
                "mmx.cross-org.circuit.recovery-duration-ms=30000",
                // Leg B under test.
                "mmx.cross-org.outcome-topic=" + OUTCOME_TOPIC,
                "mmx.cross-org.dead-letter-topic=" + DEAD_LETTER_TOPIC,
                "mmx.cross-org.consumer-max-attempts=3",
                "mmx.cross-org.consumer-enabled=true",
                "mmx.cross-org.consumer-group=" + GROUP);
        cgeg = new SpringApplicationBuilder(MmxApplication.class)
                .run(properties.stream().map(p -> "--" + p).toArray(String[]::new));

        Properties producerProps = new Properties();
        producerProps.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        producerProps.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        producerProps.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        producer = new KafkaProducer<>(producerProps);

        Properties readerProps = new Properties();
        readerProps.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        readerProps.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        readerProps.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        deadLetterReader = new KafkaConsumer<>(readerProps);
        TopicPartition dlq = new TopicPartition(DEAD_LETTER_TOPIC, 0);
        deadLetterReader.assign(List.of(dlq));
        deadLetterReader.seekToBeginning(List.of(dlq));
    }

    @AfterAll
    static void stop() {
        if (deadLetterReader != null) {
            deadLetterReader.close();
        }
        if (producer != null) {
            producer.close();
        }
        if (cgeg != null) {
            cgeg.close();
        }
    }

    @Test
    @Order(1)
    void an_outcome_for_an_unknown_routing_id_is_dead_lettered_after_three_attempts_with_diagnostics() throws Exception {
        String value = outcomeJson("EXECUTED", UUID.randomUUID(), """
                "executedAt": "%s",
                "executedRate": 3.55,
                "institutionCode": "HSBC-01",
                "dealingReference": "DL-001",
                "contractNumber": "CN-NEW"
                """.formatted(Instant.now()));
        Instant sentAt = Instant.now();

        RecordMetadata source = send(OWN_LE, value);
        ConsumerRecord<String, String> deadLetter = awaitDeadLetter(value);

        assertThat(Duration.between(sentAt, Instant.now()))
                .as("two 1 s retries happened before the third failure was dead-lettered")
                .isGreaterThanOrEqualTo(Duration.ofMillis(1_900));
        assertThat(deadLetter.key()).isEqualTo(OWN_LE);
        assertThat(deadLetter.value()).isEqualTo(value);
        assertThat(header(deadLetter, "mmx-dlq-failure-class")).isEqualTo("PAIR_INTEGRITY");
        assertThat(header(deadLetter, "mmx-dlq-failure-reason")).contains("No client-side order for routing id");
        assertThat(header(deadLetter, "mmx-dlq-source-topic")).isEqualTo(OUTCOME_TOPIC);
        assertThat(header(deadLetter, "mmx-dlq-source-partition")).isEqualTo("0");
        assertThat(header(deadLetter, "mmx-dlq-source-offset")).isEqualTo(Long.toString(source.offset()));
        assertThat(header(deadLetter, "mmx-dlq-attempts")).isEqualTo("3");
        assertThat(Instant.parse(header(deadLetter, "mmx-dlq-detected-at"))).isAfter(sentAt);
        assertCommittedPast(source.offset());
    }

    @Test
    @Order(2)
    void an_undecodable_value_is_dead_lettered_after_one_attempt_as_malformed() throws Exception {
        String value = "{this is not json";

        RecordMetadata source = send(OWN_LE, value);
        ConsumerRecord<String, String> deadLetter = awaitDeadLetter(value);

        assertThat(deadLetter.key()).isEqualTo(OWN_LE);
        assertThat(header(deadLetter, "mmx-dlq-failure-class")).isEqualTo("MALFORMED_PAYLOAD");
        assertThat(header(deadLetter, "mmx-dlq-attempts")).isEqualTo("1");
        assertThat(header(deadLetter, "mmx-dlq-source-offset")).isEqualTo(Long.toString(source.offset()));
        assertCommittedPast(source.offset());
    }

    @Test
    @Order(3)
    void a_record_without_a_value_is_dead_lettered_as_malformed() throws Exception {
        RecordMetadata source = producer.send(new ProducerRecord<>(OUTCOME_TOPIC, "tombstone-" + RUN, null)).get();

        ConsumerRecord<String, String> deadLetter = awaitDeadLetterByKey("tombstone-" + RUN);

        assertThat(deadLetter.value()).isNull();
        assertThat(header(deadLetter, "mmx-dlq-failure-class")).isEqualTo("MALFORMED_PAYLOAD");
        assertThat(header(deadLetter, "mmx-dlq-source-offset")).isEqualTo(Long.toString(source.offset()));
    }

    @Test
    @Order(4)
    void a_leg_b_accepted_closes_an_order_whose_leg_a_was_silent_and_the_consumer_advances() throws Exception {
        MoneyMarketOrder received = intakeOrderWhileLegAIsSilent();
        RoutingId routingId = RoutingId.fromClientOrderId(received.getId());
        OrderRepository orders = cgeg.getBean(OrderRepository.class);

        send(OWN_LE, outcomeJson("ACCEPTED", routingId.value(), "\"acceptedAt\": \"" + Instant.now() + "\""));

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(orders.findById(received.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.ROUTED));
        assertThat(deadLetters).as("nothing about this order was dead-lettered")
                .noneMatch(r -> r.value() != null && r.value().contains(routingId.value().toString()));
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /**
     * Saves a client-side order through the real silence path: {@link RemoteRoutedOrderIntake} with a
     * leg-A gateway that is silent (transient failure). The order stays RECEIVED and, per "silence is never
     * terminal", must already carry its routing id so a later leg-B outcome can find it.
     */
    private MoneyMarketOrder intakeOrderWhileLegAIsSilent() {
        LegalEntityCode client = new LegalEntityCode(OWN_LE);
        LegalEntityCode hub = new LegalEntityCode("LOC");
        InstitutionRepository institutions = cgeg.getBean(InstitutionRepository.class);
        ClientEnablementRepository enablements = cgeg.getBean(ClientEnablementRepository.class);
        OrderRepository orders = cgeg.getBean(OrderRepository.class);

        Institution onboarded = institutions.save(Institution.onboardFromGrant(
                "E2E-SILENT-" + RUN, "E2E Bank", new HubInstitutionLink(hub, "HUB-E2E-" + RUN), client,
                CounterpartyAccounts.of("CGD-E2E-T", "CGD-E2E-OC")));
        enablements.save(client, new ClientEnablement(onboarded.getInstitutionCode(), "EUR", Set.of(Tenor._3M), Set.of()));

        Clock clock = cgeg.getBean(Clock.class);
        UnitOfWork unitOfWork = cgeg.getBean(UnitOfWork.class);
        LegARequestOutbox outbox = cgeg.getBean(LegARequestOutbox.class);
        AuditLogger auditLogger = cgeg.getBean(AuditLogger.class);
        LegAHandshake silentLegA = new LegAHandshake(
                request -> {
                    throw new RemoteRoutingTransientFailureException("leg A silent");
                },
                orders, outbox, unitOfWork, auditLogger, clock);
        RemoteRoutedOrderIntake intake = new RemoteRoutedOrderIntake(
                (clientLe, clientPortfolio, hubLe) -> Optional.of(new PortfolioNumber("LOC-E2E-001")),
                institutions, enablements, orders, outbox, silentLegA, unitOfWork, auditLogger, clock);

        IntakeUseCase.Result result = intake.completeIntake(
                new ReceiveOrderCommand(
                        new ExternalOrderReference("E2E-DLQ-" + RUN),
                        client,
                        OrderType.TERM,
                        OrderOperation.SUBSCRIPTION,
                        new PortfolioNumber("CGD-PM-E2E"),
                        "EUR",
                        new BigDecimal("1000000"),
                        LocalDate.now().plusDays(2),
                        null,
                        Tenor._3M,
                        null,
                        null,
                        onboarded.getInstitutionCode()),
                LegalEntity.tradingClient(client, new OrganisationCode("CGEG"), LegalEntity.tradingHub(hub, new OrganisationCode("LODH"))));

        assertThat(result.status()).as("silent leg A leaves the order RECEIVED").isEqualTo(OrderStatus.RECEIVED);
        return orders.findById(result.orderId()).orElseThrow();
    }

    private static String outcomeJson(String outcomeType, UUID routingId, String variantFields) {
        return """
                {"eventType":"RoutingOutcomeV1","outcomeType":"%s","originatingLegalEntityCode":"%s",
                 "routingId":"%s","occurredAt":"%s",%s}
                """.formatted(outcomeType, OWN_LE, routingId, Instant.now(), variantFields);
    }

    private static RecordMetadata send(String key, String value) throws Exception {
        return producer.send(new ProducerRecord<>(OUTCOME_TOPIC, key, value)).get();
    }

    private static ConsumerRecord<String, String> awaitDeadLetter(String value) {
        return awaitDeadLetter(r -> value.equals(r.value()), "value " + value);
    }

    private static ConsumerRecord<String, String> awaitDeadLetterByKey(String key) {
        return awaitDeadLetter(r -> key.equals(r.key()), "key " + key);
    }

    private static ConsumerRecord<String, String> awaitDeadLetter(
            java.util.function.Predicate<ConsumerRecord<String, String>> match, String description) {
        return await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(200))
                .until(() -> {
                    deadLetterReader.poll(Duration.ofMillis(200)).forEach(deadLetters::add);
                    return deadLetters.stream().filter(match).findFirst();
                }, Optional::isPresent)
                .orElseThrow(() -> new AssertionError("nothing dead-lettered for " + description));
    }

    private static void assertCommittedPast(long sourceOffset) {
        try (AdminClient admin = AdminClient.create(Map.<String, Object>of(
                "bootstrap.servers", SharedKafkaTestBroker.bootstrapServers()))) {
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                Map<TopicPartition, OffsetAndMetadata> committed =
                        admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata().get();
                OffsetAndMetadata offset = committed.get(new TopicPartition(OUTCOME_TOPIC, 0));
                assertThat(offset).as("an offset is committed for the group").isNotNull();
                assertThat(offset.offset()).as("the consumer advanced past the dead-lettered record")
                        .isGreaterThan(sourceOffset);
            });
        }
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        var header = record.headers().lastHeader(name);
        assertThat(header).as("header " + name).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8);
    }
}
