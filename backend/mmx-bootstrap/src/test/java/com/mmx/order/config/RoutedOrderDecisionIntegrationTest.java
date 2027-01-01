package com.mmx.order.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mmx.order.MmxApplication;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.DelegatedGrantRepository;
import com.mmx.order.application.port.out.InstitutionRepository;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RoutedOrderDecisions;
import com.mmx.order.domain.model.CounterpartyAccounts;
import com.mmx.order.domain.model.DelegatedInstitutionGrant;
import com.mmx.order.domain.model.Institution;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import com.mmx.order.support.SharedPostgresTestBase;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * The hub's one durable decision per routed order, over HTTP on PostgreSQL (spec {@code order-routing}: the hub
 * keeps one decision per routed order; it refuses a passed value date).
 *
 * <p>A concurrent request is modelled by a transaction the test holds open with a decision in it. That the request
 * waits is read from PostgreSQL's own lock view, never from elapsed time.
 */
@Tag("integration")
@TestPropertySource(properties = {
        "mmx.cross-org.role=hub",
        "mmx.cross-org.hub-legal-entity-code=LOC",
        "mmx.cross-org.outcome-topic=mmx.routed-order-outcome.TEST",
        "mmx.cross-org.credentials.test-par-key=PAR",
        // The leg-B relay has no off switch: after its first poll it stays quiet for the whole class.
        "mmx.routing-outcome.outbox.poll-interval-ms=3600000",
        "mmx.oncall.outbox.relay-enabled=false",
})
@SpringBootTest(classes = MmxApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("rest-test")
class RoutedOrderDecisionIntegrationTest extends SharedPostgresTestBase {

    private static final LegalEntityCode LOC = new LegalEntityCode("LOC");
    private static final LegalEntityCode PAR = new LegalEntityCode("PAR");

    @LocalServerPort
    private int port;

    @Autowired
    RoutedOrderDecisions routedOrderDecisions;

    @Autowired
    InstitutionRepository institutionRepository;

    @Autowired
    DelegatedGrantRepository delegatedGrantRepository;

    @Autowired
    Clock clock;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    JdbcTemplate jdbc;

    private final HttpClient httpClient =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void aRefusedRequest_repeatedAfterTheGrantIsCorrected_getsTheSameRefusal() throws Exception {
        String institution = institutionGranting("DECISION-01", Tenor._3M);
        UUID routingId = UUID.randomUUID();
        String body = body(routingId, institution, futureDate(), "6M");

        HttpResponse<String> first = post(body);
        grant(institution, Tenor._3M, Tenor._6M);
        HttpResponse<String> repeat = post(body);

        assertThat(first.statusCode()).as(first.body()).isEqualTo(422);
        assertThat(repeat.statusCode()).as(repeat.body()).isEqualTo(422);
        assertThat(reason(repeat)).isEqualTo(reason(first));
        assertThat(hubOrders(routingId)).isZero();
        assertThat(outboxRows(routingId)).isZero();
    }

    @Test
    void aRequestWaitsForARefusalNotYetCommitted_andGetsThatRefusal() throws Exception {
        String institution = institutionGranting("DECISION-02", Tenor._3M);
        UUID routingId = UUID.randomUUID();

        CompletableFuture<HttpResponse<String>> waiting = new TransactionTemplate(transactionManager).execute(tx -> {
            holdARefusal(routingId, "refused by the first request");
            CompletableFuture<HttpResponse<String>> request =
                    postAsync(body(routingId, institution, futureDate(), "3M"));
            awaitRequestsWaitingForTheDecision(1);
            assertThat(request).isNotDone();
            return request;
        });

        HttpResponse<String> response = waiting.get(20, TimeUnit.SECONDS);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(422);
        assertThat(reason(response)).isEqualTo("refused by the first request");
        assertThat(hubOrders(routingId)).isZero();
        assertThat(outboxRows(routingId)).isZero();
    }

    @Test
    void aRequestWaitingForARefusalThatRollsBack_isDecidedOnItsOwnMerits() throws Exception {
        String institution = institutionGranting("DECISION-03", Tenor._3M);
        UUID routingId = UUID.randomUUID();

        CompletableFuture<HttpResponse<String>> waiting = new TransactionTemplate(transactionManager).execute(tx -> {
            holdARefusal(routingId, "never committed");
            CompletableFuture<HttpResponse<String>> request =
                    postAsync(body(routingId, institution, futureDate(), "3M"));
            awaitRequestsWaitingForTheDecision(1);
            assertThat(request).isNotDone();
            rollBack(tx);
            return request;
        });

        HttpResponse<String> response = waiting.get(20, TimeUnit.SECONDS);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(hubOrders(routingId)).isEqualTo(1);
        assertThat(acceptedOutboxRows(routingId)).isEqualTo(1);
    }

    @Test
    void simultaneousValidRequests_areAllAccepted_andCreateOneOrder() throws Exception {
        String institution = institutionGranting("DECISION-04", Tenor._3M);
        UUID routingId = UUID.randomUUID();
        String body = body(routingId, institution, futureDate(), "3M");

        // All of them are held at the insert, then let go at once.
        List<CompletableFuture<HttpResponse<String>>> requests =
                new TransactionTemplate(transactionManager).execute(tx -> {
                    holdARefusal(routingId, "never committed");
                    List<CompletableFuture<HttpResponse<String>>> sent = new ArrayList<>();
                    for (int i = 0; i < 4; i++) {
                        sent.add(postAsync(body));
                    }
                    awaitRequestsWaitingForTheDecision(4);
                    rollBack(tx);
                    return sent;
                });

        for (CompletableFuture<HttpResponse<String>> request : requests) {
            HttpResponse<String> response = request.get(20, TimeUnit.SECONDS);
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        }
        assertThat(hubOrders(routingId)).isEqualTo(1);
        assertThat(acceptedOutboxRows(routingId)).isEqualTo(1);
    }

    @Test
    void yesterdaysValueDate_isRefused_andTodaysIsAccepted() throws Exception {
        String institution = institutionGranting("DECISION-05", Tenor._3M);
        LocalDate today = clock.today();

        HttpResponse<String> passed = post(body(UUID.randomUUID(), institution, today.minusDays(1), "3M"));
        HttpResponse<String> notPassed = post(body(UUID.randomUUID(), institution, today, "3M"));

        assertThat(passed.statusCode()).as(passed.body()).isEqualTo(422);
        assertThat(reason(passed)).isEqualTo("Value date " + today.minusDays(1) + " has passed");
        assertThat(notPassed.statusCode()).as(notPassed.body()).isEqualTo(200);
    }

    @Test
    void aPassedValueDate_isStillAccepted_whenTheHubSideOrderExists() throws Exception {
        String institution = institutionGranting("DECISION-06", Tenor._3M);
        UUID routingId = UUID.randomUUID();
        HttpResponse<String> first = post(body(routingId, institution, clock.today(), "3M"));

        HttpResponse<String> late = post(body(routingId, institution, clock.today().minusDays(1), "3M"));

        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(late.statusCode()).as(late.body()).isEqualTo(200);
        assertThat(hubOrders(routingId)).isEqualTo(1);
    }

    @Test
    void recordingADecisionWithoutATransaction_fails() {
        assertThatThrownBy(() -> routedOrderDecisions.recordUnlessDecided(
                        PAR, new RoutingId(UUID.randomUUID()), new RemoteRoutingResponse.Reject("no transaction"),
                        clock.now()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    /** A hub-native institution of this class's own, granted to PAR in EUR for the given tenors. */
    private String institutionGranting(String code, Tenor... tenors) {
        institutionRepository.save(Institution.createNative(
                code, "Bank " + code, LOC, CounterpartyAccounts.of("LOC-T", "LOC-OC")));
        grant(code, tenors);
        return code;
    }

    private void grant(String institution, Tenor... tenors) {
        delegatedGrantRepository.save(
                new DelegatedInstitutionGrant(institution, PAR, "EUR", Set.of(tenors), Set.of(), true));
    }

    private void holdARefusal(UUID routingId, String reason) {
        assertThat(routedOrderDecisions.recordUnlessDecided(
                        PAR, new RoutingId(routingId), new RemoteRoutingResponse.Reject(reason), clock.now()))
                .isEmpty();
    }

    private static void rollBack(TransactionStatus transaction) {
        transaction.setRollbackOnly();
    }

    private void awaitRequestsWaitingForTheDecision(int requests) {
        // Polled on Awaitility's own thread, so on a connection outside the held transaction.
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(jdbc.queryForObject(
                        "select count(*) from pg_stat_activity where datname = current_database()"
                                + " and wait_event_type = 'Lock' and query ilike '%routed_order_decision%'",
                        Integer.class))
                .as("requests waiting for the uncommitted decision")
                .isEqualTo(requests));
    }

    private LocalDate futureDate() {
        return clock.today().plusDays(10);
    }

    private String reason(HttpResponse<String> response) throws Exception {
        return json.readTree(response.body()).path("reason").asText();
    }

    private int hubOrders(UUID routingId) {
        return jdbc.queryForObject(
                "select count(*) from money_market_order where routing_id = ? and originating_legal_entity_code = 'PAR'",
                Integer.class, routingId);
    }

    private int outboxRows(UUID routingId) {
        return jdbc.queryForObject(
                "select count(*) from routing_outcome_outbox where routing_id = ?", Integer.class, routingId);
    }

    private int acceptedOutboxRows(UUID routingId) {
        return jdbc.queryForObject(
                "select count(*) from routing_outcome_outbox where routing_id = ? and outcome_type = 'ACCEPTED'",
                Integer.class, routingId);
    }

    private static String body(UUID routingId, String institution, LocalDate valueDate, String tenor) {
        return """
                {
                  "routingId": "%s",
                  "portfolioNumber": "PAR-LOC-001",
                  "institutionCode": "%s",
                  "clientCounterpartyAccount": "PAR-BI-T",
                  "originatingExternalOrderReference": "PAR-DEC-%s",
                  "currency": "EUR",
                  "amount": 1000000,
                  "valueDate": "%s",
                  "orderType": "TERM",
                  "orderOperation": "SUBSCRIPTION",
                  "tenor": "%s"
                }
                """.formatted(routingId, institution, routingId, valueDate, tenor);
    }

    private HttpResponse<String> post(String body) throws Exception {
        return postAsync(body).get(30, TimeUnit.SECONDS);
    }

    private CompletableFuture<HttpResponse<String>> postAsync(String body) {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/cross-org/routed-orders"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("X-MMX-CrossOrg-Key", "test-par-key")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }
}
