package com.mmx.order.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mmx.order.MmxApplication;
import com.mmx.order.application.command.ReceiveOrderCommand;
import com.mmx.order.application.port.in.ApplyRemoteOrderOutcomeUseCase;
import com.mmx.order.application.port.in.RemoteOrderOutcome;
import com.mmx.order.application.port.in.ResendLegAUseCase;
import com.mmx.order.application.port.out.AuditLogger;
import com.mmx.order.application.port.out.ClientEnablementRepository;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.ExternalIdentityGateway;
import com.mmx.order.application.port.out.InstitutionRepository;
import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.LegalEntityRepository;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.UnitOfWork;
import com.mmx.order.application.service.LegAHandshake;
import com.mmx.order.application.service.RemoteRoutedOrderIntake;
import com.mmx.order.domain.model.ClientEnablement;
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.CounterpartyAccounts;
import com.mmx.order.domain.model.DealingReference;
import com.mmx.order.domain.model.ExecutionDetails;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.HubInstitutionLink;
import com.mmx.order.domain.model.Institution;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import com.mmx.order.support.SharedPostgresTestBase;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * Remote intake of a client deployment over real HTTP and PostgreSQL, against a programmable stub hub (spec
 * {@code order-routing}: the client-side order is committed before Leg A; silence is never terminal; a Leg B
 * outcome takes precedence over a late Leg A answer; spec {@code money-market-order-lifecycle}: intake
 * idempotency by external reference).
 *
 * <p>The resend relay is off: the tests drive {@link ResendLegAUseCase} themselves. The backoff is shortened so
 * that a stored request is soon due again. The {@code rest-test} profile is not active: its seeders assume a hub.
 */
@Tag("integration")
@TestPropertySource(properties = {
        "mmx.organisation.code=CGEG",
        "mmx.cross-org.role=client",
        "mmx.cross-org.own-legal-entity-codes=CGD",
        "mmx.cross-org.remote-routing-gateway.credential-key=test-client-key",
        "mmx.cross-org.circuit.failure-threshold=3",
        "mmx.cross-org.circuit.recovery-duration-ms=30000",
        "mmx.cross-org.consumer-enabled=false",
        "mmx.leg-a.outbox.relay-enabled=false",
        "mmx.leg-a.outbox.initial-backoff-ms=200",
        "mmx.leg-a.outbox.max-backoff-ms=400",
        "mmx.backoffice.outbox.relay-enabled=false",
        "mmx.oncall.outbox.relay-enabled=false",
        "mmx.institution.outbox.relay-enabled=false",
})
@SpringBootTest(classes = MmxApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RemoteIntakeLegAIntegrationTest extends SharedPostgresTestBase {

    private static final LegalEntityCode CGD = new LegalEntityCode("CGD");
    private static final LegalEntityCode LOC = new LegalEntityCode("LOC");
    private static final String INSTITUTION = "CGD-LEGA-01";
    private static final String PORTFOLIO = "CGD-PM-1";
    /** Identity resolution for this portfolio waits until two submissions are in it. */
    private static final String RACING_PORTFOLIO = "CGD-PM-RACE";

    private static final StubHub HUB = StubHub.start();

    @DynamicPropertySource
    static void stubHubEndpoints(DynamicPropertyRegistry registry) {
        registry.add("mmx.cross-org.remote-routing-gateway.base-url", HUB::baseUrl);
        registry.add("mmx.cross-org.external-identity.base-url", HUB::baseUrl);
    }

    @AfterAll
    static void stopHub() {
        HUB.stop();
    }

    @Autowired
    ResendLegAUseCase resendLegA;

    @Autowired
    ApplyRemoteOrderOutcomeUseCase applyRemoteOrderOutcome;

    @Autowired
    OrderRepository orderRepository;

    @Autowired
    LegARequestOutbox outbox;

    @Autowired
    UnitOfWork unitOfWork;

    @Autowired
    AuditLogger auditLogger;

    @Autowired
    Clock clock;

    @Autowired
    ExternalIdentityGateway externalIdentityGateway;

    @Autowired
    InstitutionRepository institutionRepository;

    @Autowired
    ClientEnablementRepository clientEnablementRepository;

    @Autowired
    LegalEntityRepository legalEntityRepository;

    @Autowired
    DataSource dataSource;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @LocalServerPort
    int port;

    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json = new ObjectMapper();

    @BeforeAll
    void onboardTheInstitution() {
        institutionRepository.save(Institution.onboardFromGrant(
                INSTITUTION, "Leg A Bank", new HubInstitutionLink(LOC, "SGX-01"), CGD,
                CounterpartyAccounts.of("CGD-SGX-T", "CGD-SGX-OC")));
        clientEnablementRepository.save(CGD, new ClientEnablement(INSTITUTION, "EUR", Set.of(Tenor._3M), Set.of()));
    }

    @Test
    void aRepeatDuringASlowFirstRequest_isAnsweredWithTheSameOrder_andTheHubSeesOneRoutingId() throws Exception {
        String reference = newReference();
        Hold hold = HUB.holdNext(reference);
        CompletableFuture<HttpResponse<String>> first = submitAsync(reference);
        hold.awaitArrival();

        HttpResponse<String> repeat = submit(reference);
        hold.release();

        assertThat(repeat.statusCode()).as(repeat.body()).isEqualTo(200);
        assertThat(field(repeat, "status")).isEqualTo("RECEIVED");
        HttpResponse<String> answered = first.get(20, TimeUnit.SECONDS);
        assertThat(answered.statusCode()).as(answered.body()).isEqualTo(201);
        assertThat(field(answered, "orderId")).isEqualTo(field(repeat, "orderId"));
        assertThat(field(answered, "status")).isEqualTo("ROUTED");
        assertThat(HUB.legABodies(reference)).hasSize(1);
        assertThat(storedOrders(reference)).isEqualTo(1);
    }

    @Test
    void whileTheHubHoldsTheRequest_theOrderIsReadableAsReceived_andNoPooledConnectionIsInUse() throws Exception {
        String reference = newReference();
        Hold hold = HUB.holdNext(reference);
        CompletableFuture<HttpResponse<String>> intake = submitAsync(reference);
        hold.awaitArrival();
        try {
            await().atMost(Duration.ofSeconds(3)).untilAsserted(() -> assertThat(
                            ((HikariDataSource) dataSource).getHikariPoolMXBean().getActiveConnections())
                    .as("pooled connections in use during the hub call")
                    .isZero());

            JsonNode order = read(orderId(reference));
            assertThat(order.path("status").asText()).isEqualTo("RECEIVED");
            assertThat(order.path("awaitingHubSince").asText())
                    .isNotBlank()
                    .isEqualTo(order.path("createdAt").asText());
            JsonNode listed = listedOnTheClientView(orderId(reference));
            assertThat(listed.path("status").asText()).isEqualTo("RECEIVED");
            assertThat(listed.path("awaitingHubSince").asText()).isEqualTo(listed.path("createdAt").asText());
        } finally {
            hold.release();
        }
        assertThat(field(intake.get(20, TimeUnit.SECONDS), "status")).isEqualTo("ROUTED");
    }

    @Test
    void legBOutcomesAppliedDuringTheCall_surviveTheLateAccept() throws Exception {
        String reference = newReference();
        Hold hold = HUB.holdNext(reference);
        CompletableFuture<HttpResponse<String>> intake = submitAsync(reference);
        hold.awaitArrival();
        UUID orderId = orderId(reference);
        RoutingId routingId = RoutingId.fromClientOrderId(orderId);
        try {
            applyRemoteOrderOutcome.apply(new RemoteOrderOutcome.Accepted(CGD, routingId, Instant.now()));
            applyRemoteOrderOutcome.apply(new RemoteOrderOutcome.Executed(
                    CGD, routingId,
                    new ExecutionDetails(
                            new BigDecimal("3.55"), "Leg A Bank", "SGX-01", Instant.now(),
                            new DealingReference("DL-LEGB"), new ContractNumber("CN-HUB-LEGB")),
                    Instant.now()));
        } finally {
            hold.release();
        }

        HttpResponse<String> answered = intake.get(20, TimeUnit.SECONDS);

        assertThat(answered.statusCode()).as(answered.body()).isEqualTo(201);
        assertThat(field(answered, "status")).isEqualTo("EXECUTED");
        assertThat(storedStatus(reference)).isEqualTo("EXECUTED");
        assertThat(audited(orderId, "ORDER_ROUTED")).as("leg A changed nothing").isZero();
        assertThat(requestStatus(orderId)).isEqualTo("CLOSED");
    }

    @Test
    void anOrderCommittedWithItsRequestButNeverSent_isRoutedByTheResend() {
        String reference = newReference();
        intakeThatStopsBeforeSending(reference);
        assertThat(storedStatus(reference)).isEqualTo("RECEIVED");
        assertThat(HUB.legABodies(reference)).isEmpty();

        resendUntil(() -> assertThat(storedStatus(reference)).isEqualTo("ROUTED"));

        assertThat(HUB.legABodies(reference)).hasSize(1);
        assertThat(audited(orderId(reference), "ORDER_ROUTED")).isEqualTo(1);
    }

    @Test
    void aDroppedFirstAnswer_leavesTheOrderReceived_andAResendOfTheSameBodyRoutesIt() throws Exception {
        String reference = newReference();
        HUB.script(reference, Answer.DROP, Answer.ACCEPT);

        HttpResponse<String> intake = submit(reference);

        assertThat(intake.statusCode()).as(intake.body()).isEqualTo(201);
        assertThat(field(intake, "status")).isEqualTo("RECEIVED");
        resendUntil(() -> assertThat(storedStatus(reference)).isEqualTo("ROUTED"));
        List<String> sent = HUB.legABodies(reference);
        assertThat(sent).hasSize(2);
        assertThat(sent.get(1)).isEqualTo(sent.get(0));
        assertThat(audited(orderId(reference), "ORDER_ROUTED")).isEqualTo(1);
    }

    @Test
    void aResend_repeatsTheOriginalTerms_afterTheCounterpartyAccountChanged() throws Exception {
        String institutionCode = "CGD-LEGA-02";
        institutionRepository.save(Institution.onboardFromGrant(
                institutionCode, "Moving Bank", new HubInstitutionLink(LOC, "SGX-02"), CGD,
                CounterpartyAccounts.of("CGD-ACC-BEFORE", "CGD-ACC-OC")));
        clientEnablementRepository.save(CGD, new ClientEnablement(institutionCode, "EUR", Set.of(Tenor._3M), Set.of()));
        String reference = newReference();
        HUB.script(reference, Answer.DROP, Answer.ACCEPT);
        assertThat(field(submit(reference, PORTFOLIO, institutionCode), "status")).isEqualTo("RECEIVED");

        Institution institution = institutionRepository.findByInstitutionCode(institutionCode).orElseThrow();
        institution.changeAccounts(CounterpartyAccounts.of("CGD-ACC-AFTER", "CGD-ACC-OC"));
        institutionRepository.save(institution);
        resendUntil(() -> assertThat(storedStatus(reference)).isEqualTo("ROUTED"));

        List<String> sent = HUB.legABodies(reference);
        assertThat(sent).hasSize(2);
        assertThat(sent.get(1)).contains("CGD-ACC-BEFORE").isEqualTo(sent.get(0));
    }

    @Test
    void anUnansweredResend_doesNotRestartTheWait() throws Exception {
        String reference = newReference();
        HUB.script(reference, Answer.DROP, Answer.DROP, Answer.ACCEPT);
        assertThat(field(submit(reference), "status")).isEqualTo("RECEIVED");
        String waitingSince = read(orderId(reference)).path("awaitingHubSince").asText();
        assertThat(waitingSince).isNotBlank();

        resendUntil(() -> assertThat(HUB.legABodies(reference)).hasSize(2));

        JsonNode order = read(orderId(reference));
        assertThat(order.path("status").asText()).isEqualTo("RECEIVED");
        assertThat(order.path("awaitingHubSince").asText()).isEqualTo(waitingSince);
        resendUntil(() -> assertThat(storedStatus(reference)).isEqualTo("ROUTED"));
    }

    @Test
    void aRefusalOnAResend_rejectsTheOrderWithTheHubsReason() throws Exception {
        String reference = newReference();
        HUB.script(reference, Answer.DROP, Answer.refuse("grant revoked for CGD"));
        assertThat(field(submit(reference), "status")).isEqualTo("RECEIVED");

        resendUntil(() -> assertThat(storedStatus(reference)).isEqualTo("REJECTED"));

        JsonNode order = read(orderId(reference));
        assertThat(order.path("status").asText()).isEqualTo("REJECTED");
        assertThat(order.path("rejectionOrigin").asText()).isEqualTo("ROUTING_FAILURE");
        assertThat(order.path("rejectionReason").asText()).isEqualTo("grant revoked for CGD");
        assertThat(audited(orderId(reference), "ORDER_ROUTING_REJECTED")).isEqualTo(1);
    }

    @Test
    void a400ForOneOrder_doesNotHoldUpAnother() throws Exception {
        String unanswerable = newReference();
        HUB.script(unanswerable, Answer.BAD_REQUEST);
        assertThat(field(submit(unanswerable), "status")).isEqualTo("RECEIVED");
        String waiting = newReference();
        HUB.script(waiting, Answer.DROP, Answer.ACCEPT);
        assertThat(field(submit(waiting), "status")).isEqualTo("RECEIVED");

        // Four 400s are more than the circuit's threshold of three.
        resendUntil(() -> {
            assertThat(storedStatus(waiting)).isEqualTo("ROUTED");
            assertThat(HUB.legABodies(unanswerable)).hasSizeGreaterThanOrEqualTo(4);
        });

        assertThat(storedStatus(unanswerable)).isEqualTo("RECEIVED");
        assertThat(requestStatus(orderId(unanswerable))).isEqualTo("PENDING");
        assertThat(field(submit(newReference()), "status")).as("the circuit stayed closed").isEqualTo("ROUTED");
    }

    @Test
    void twoSimultaneousSubmissions_giveOneCreatedAndOneDuplicate() throws Exception {
        String reference = newReference();

        CompletableFuture<HttpResponse<String>> one = submitAsync(reference, RACING_PORTFOLIO);
        CompletableFuture<HttpResponse<String>> other = submitAsync(reference, RACING_PORTFOLIO);
        HttpResponse<String> first = one.get(20, TimeUnit.SECONDS);
        HttpResponse<String> second = other.get(20, TimeUnit.SECONDS);

        assertThat(List.of(first.statusCode(), second.statusCode()))
                .as("%s / %s", first.body(), second.body())
                .containsExactlyInAnyOrder(201, 200);
        assertThat(field(second, "orderId")).isEqualTo(field(first, "orderId"));
        assertThat(HUB.legABodies(reference)).hasSize(1);
        assertThat(storedOrders(reference)).isEqualTo(1);
    }

    @Test
    void aLegBAccept_waitsForARefusalBeingApplied_andLeavesTheOrderRejected() throws Exception {
        String reference = newReference();
        intakeThatStopsBeforeSending(reference);
        UUID orderId = orderId(reference);
        RoutingId routingId = RoutingId.fromClientOrderId(orderId);

        CompletableFuture<Void> legB = unitOfWork.execute(() -> {
            // What leg A does with a refusal, held open before its commit.
            MoneyMarketOrder order = orderRepository.findByIdForUpdate(orderId).orElseThrow();
            order.rejectAsRoutingFailure("grant revoked for CGD", clock.now());
            orderRepository.save(order);
            outbox.close(routingId);

            CompletableFuture<Void> apply = CompletableFuture.runAsync(
                    () -> applyRemoteOrderOutcome.apply(
                            new RemoteOrderOutcome.Accepted(CGD, routingId, Instant.now())),
                    Executors.newVirtualThreadPerTaskExecutor());
            awaitAWriterWaitingForTheOrder();
            assertThat(apply).isNotDone();
            return apply;
        });
        legB.get(20, TimeUnit.SECONDS);

        assertThat(storedStatus(reference)).isEqualTo("REJECTED");
        JsonNode order = read(orderId);
        assertThat(order.path("rejectionReason").asText()).isEqualTo("grant revoked for CGD");
        assertThat(order.path("rejectionOrigin").asText()).isEqualTo("ROUTING_FAILURE");
    }

    @Test
    void afterARefusal_theSameReferenceStaysRejected_andANewReferenceIsSentAfresh() throws Exception {
        String refused = newReference();
        HUB.script(refused, Answer.refuse("grant revoked for CGD"), Answer.ACCEPT);
        HttpResponse<String> first = submit(refused);
        assertThat(field(first, "status")).isEqualTo("REJECTED");

        HttpResponse<String> repeat = submit(refused);

        assertThat(repeat.statusCode()).as(repeat.body()).isEqualTo(200);
        assertThat(field(repeat, "status")).isEqualTo("REJECTED");
        assertThat(field(repeat, "orderId")).isEqualTo(field(first, "orderId"));
        assertThat(HUB.legABodies(refused)).hasSize(1);
        assertThat(requestStatus(orderId(refused))).as("nothing left to resend").isEqualTo("CLOSED");

        String again = newReference();
        HttpResponse<String> second = submit(again);

        assertThat(second.statusCode()).as(second.body()).isEqualTo(201);
        assertThat(field(second, "status")).isEqualTo("ROUTED");
        assertThat(sentRoutingId(again)).isNotEqualTo(sentRoutingId(refused));
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private void awaitAWriterWaitingForTheOrder() {
        // Polled on Awaitility's own thread, so on a connection outside the held unit of work.
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM pg_stat_activity WHERE datname = current_database()"
                                + " AND wait_event_type = 'Lock' AND query ILIKE '%money_market_order%'",
                        Integer.class))
                .as("sessions waiting for the order row")
                .isEqualTo(1));
    }

    private String sentRoutingId(String reference) throws IOException {
        return json.readTree(HUB.legABodies(reference).get(0)).path("routingId").asText();
    }

    /** The client deployment stops after its commit: the real intake, with a Leg A that never leaves it. */
    private void intakeThatStopsBeforeSending(String reference) {
        LegAHandshake stopping = new LegAHandshake(
                request -> {
                    throw new SimulatedStop();
                },
                orderRepository, outbox, unitOfWork, auditLogger, clock);
        RemoteRoutedOrderIntake intake = new RemoteRoutedOrderIntake(
                externalIdentityGateway, institutionRepository, clientEnablementRepository, orderRepository,
                outbox, stopping, unitOfWork, auditLogger, clock);
        ReceiveOrderCommand command = new ReceiveOrderCommand(
                new ExternalOrderReference(reference),
                CGD,
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                new PortfolioNumber(PORTFOLIO),
                "EUR",
                new BigDecimal("1000000.00"),
                LocalDate.now().plusDays(10),
                null,
                Tenor._3M,
                null,
                null,
                INSTITUTION);
        assertThatThrownBy(() -> intake.completeIntake(command, legalEntityRepository.findByCode(CGD).orElseThrow()))
                .isInstanceOf(SimulatedStop.class);
    }

    /** Runs the resend until the assertion holds; a stored request becomes due again after its backoff. */
    private void resendUntil(Runnable assertion) {
        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
            resendLegA.resendDue(20);
            assertion.run();
        });
    }

    private static String newReference() {
        return "CGD-LEGA-" + UUID.randomUUID();
    }

    private UUID orderId(String reference) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM money_market_order WHERE external_order_reference = ?", UUID.class, reference);
    }

    private String storedStatus(String reference) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM money_market_order WHERE external_order_reference = ?", String.class, reference);
    }

    private int storedOrders(String reference) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM money_market_order WHERE external_order_reference = ?",
                Integer.class,
                reference);
    }

    private String requestStatus(UUID orderId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM leg_a_request_outbox WHERE client_order_id = ?", String.class, orderId);
    }

    private int audited(UUID orderId, String eventType) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM order_audit_log WHERE order_id = ? AND event_type = ?",
                Integer.class,
                orderId,
                eventType);
    }

    private HttpResponse<String> submit(String reference, String portfolio, String institutionCode)
            throws Exception {
        return submitAsync(reference, portfolio, institutionCode).get(20, TimeUnit.SECONDS);
    }

    private JsonNode listedOnTheClientView(UUID orderId) throws Exception {
        HttpResponse<String> response = httpClient.send(
                request("/api/v1/orders/client?orderType=TERM&size=100").GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        for (JsonNode listed : json.readTree(response.body()).path("content")) {
            if (orderId.toString().equals(listed.path("orderId").asText())) {
                return listed;
            }
        }
        throw new AssertionError("order " + orderId + " not listed: " + response.body());
    }

    private HttpResponse<String> submit(String reference) throws Exception {
        return submitAsync(reference).get(20, TimeUnit.SECONDS);
    }

    private CompletableFuture<HttpResponse<String>> submitAsync(String reference) {
        return submitAsync(reference, PORTFOLIO);
    }

    private CompletableFuture<HttpResponse<String>> submitAsync(String reference, String portfolio) {
        return submitAsync(reference, portfolio, INSTITUTION);
    }

    private CompletableFuture<HttpResponse<String>> submitAsync(
            String reference, String portfolio, String institutionCode) {
        String body = """
                {
                  "externalOrderReference": "%s",
                  "legalEntityCode": "CGD",
                  "orderType": "TERM",
                  "orderOperation": "SUBSCRIPTION",
                  "portfolioNumber": "%s",
                  "currency": "EUR",
                  "amount": 1000000.00,
                  "valueDate": "%s",
                  "tenor": "3M",
                  "institutionCode": "%s"
                }
                """
                .formatted(reference, portfolio, LocalDate.now().plusDays(10), institutionCode);
        return httpClient.sendAsync(
                request("/api/v1/orders").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private JsonNode read(UUID orderId) throws Exception {
        HttpResponse<String> response = httpClient.send(
                request("/api/v1/orders/" + orderId).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json.readTree(response.body());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(30))
                .header("X-User-Id", "demo-trader")
                .header("Content-Type", "application/json");
    }

    private String field(HttpResponse<String> response, String name) throws IOException {
        JsonNode value = json.readTree(response.body()).path(name);
        assertThat(value.isMissingNode()).as("%s in %s %s", name, response.statusCode(), response.body()).isFalse();
        return value.asText();
    }

    private static final class SimulatedStop extends Error {}

    /** How the stub hub answers one Leg A request. */
    private interface Answer {

        Answer ACCEPT = exchange -> StubHub.reply(
                exchange, 200, "{\"outcome\":\"ACCEPTED\",\"acceptedAt\":\"%s\"}".formatted(Instant.now()));

        Answer BAD_REQUEST = exchange -> StubHub.reply(exchange, 400, "{\"error\":\"BAD_REQUEST\"}");

        /** The request arrives, the connection closes without a response. */
        Answer DROP = HttpExchange::close;

        static Answer refuse(String reason) {
            return exchange -> StubHub.reply(
                    exchange, 422, "{\"outcome\":\"REJECTED\",\"reason\":\"%s\"}".formatted(reason));
        }

        void reply(HttpExchange exchange) throws IOException;
    }

    /** A request the hub has received and not yet answered; it is accepted on release. */
    private static final class Hold implements Answer {

        private final CountDownLatch arrived = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);

        @Override
        public void reply(HttpExchange exchange) throws IOException {
            arrived.countDown();
            try {
                released.await(8, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            Answer.ACCEPT.reply(exchange);
        }

        void awaitArrival() throws InterruptedException {
            assertThat(arrived.await(10, TimeUnit.SECONDS)).as("leg A reached the hub").isTrue();
        }

        void release() {
            released.countDown();
        }
    }

    /**
     * The LODH hub and the external identity system, as seen from the CGEG client deployment. Leg A answers are
     * scripted per external order reference, the last one repeating; an unscripted request is accepted.
     */
    private static final class StubHub {

        private final HttpServer server;
        private final ExecutorService handlers = Executors.newCachedThreadPool();
        private final ObjectMapper json = new ObjectMapper();
        private final Map<String, ConcurrentLinkedDeque<Answer>> scripts = new ConcurrentHashMap<>();
        private final Map<String, List<String>> legABodies = new ConcurrentHashMap<>();
        private final CyclicBarrier racingResolutions = new CyclicBarrier(2);

        private StubHub(HttpServer server) {
            this.server = server;
        }

        static StubHub start() {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
                StubHub hub = new StubHub(server);
                server.createContext("/api/identity/resolve", hub::resolveAccount);
                server.createContext("/api/v1/cross-org/routed-orders", hub::routedOrder);
                // Without an executor a held request would block every other one.
                server.setExecutor(hub.handlers);
                server.start();
                return hub;
            } catch (IOException e) {
                throw new IllegalStateException("Cannot start stub hub", e);
            }
        }

        String baseUrl() {
            return "http://localhost:" + server.getAddress().getPort();
        }

        void script(String reference, Answer... answers) {
            scripts.put(reference, new ConcurrentLinkedDeque<>(List.of(answers)));
        }

        Hold holdNext(String reference) {
            Hold hold = new Hold();
            script(reference, hold, Answer.ACCEPT);
            return hold;
        }

        List<String> legABodies(String reference) {
            return legABodies.getOrDefault(reference, List.of());
        }

        void stop() {
            server.stop(0);
            handlers.shutdownNow();
        }

        private void resolveAccount(HttpExchange exchange) throws IOException {
            if (exchange.getRequestURI().getQuery().contains(RACING_PORTFOLIO)) {
                try {
                    racingResolutions.await(4, TimeUnit.SECONDS);
                } catch (Exception e) {
                    reply(exchange, 500, "{}");
                    return;
                }
            }
            reply(exchange, 200, "{\"hubPortfolioNumber\":\"LOC-EUR-001\"}");
        }

        private void routedOrder(HttpExchange exchange) throws IOException {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String reference = json.readTree(body).path("originatingExternalOrderReference").asText();
            legABodies.computeIfAbsent(reference, key -> new CopyOnWriteArrayList<>()).add(body);
            ConcurrentLinkedDeque<Answer> script = scripts.get(reference);
            Answer answer = script == null ? Answer.ACCEPT : script.size() > 1 ? script.poll() : script.peek();
            answer.reply(exchange);
        }

        private static void reply(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
            exchange.close();
        }
    }
}
