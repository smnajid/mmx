package com.mmx.order.config;

import com.mmx.order.MmxApplication;
import com.mmx.order.application.port.in.AcceptRoutedHubOrderUseCase;
import com.mmx.order.support.RestTestInstitutions;
import com.mmx.order.support.RoutedClientFixture;
import com.mmx.order.support.SharedPostgresTestBase;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Boots the FULL deployment context with {@code mmx.cross-org.role=hub} — the LODH deployment
 * shape used by {@code application-lodh.yml} — against the shared Testcontainer Postgres.
 *
 * <p>Guards the hub-side cross-org wiring that only exists when the role is active: the leg-A
 * inbound use case, the transport-credential binder, the membership port, and the RoutingOutcomeV1
 * outbox + relay worker. A wiring gap here is invisible to every role-less test — the deployment
 * simply fails to start (e.g. a missing {@code java.time.Clock} bean) — so this test boots the
 * real thing and exercises the inbound endpoint's transport-proven identity: a leg-A request
 * without (or with an unknown) {@code X-MMX-CrossOrg-Key} credential must be rejected with 401
 * before any use case runs (contracts/007, "Transport-proven identity").
 */
@Tag("integration")
@TestPropertySource(properties = {
        "mmx.cross-org.role=hub",
        "mmx.cross-org.hub-legal-entity-code=LOC",
        "mmx.cross-org.outcome-topic=mmx.routed-order-outcome.TEST",
        "mmx.cross-org.credentials.test-hub-key=CGD",
        "mmx.cross-org.credentials.test-par-key=PAR",
})
@SpringBootTest(classes = MmxApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("rest-test")
class CrossOrgHubDeploymentIntegrationTest extends SharedPostgresTestBase {

    @LocalServerPort
    private int port;

    @Autowired
    AcceptRoutedHubOrderUseCase acceptRoutedHubOrderUseCase;

    @Autowired
    JdbcTemplate jdbc;

    private final HttpClient httpClient =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Test
    void hubRoleContextBoots_withLegAInboundAndOutcomeOutboxWired() {
        // Context boots (this test would fail earlier otherwise) and the hub-only beans exist.
        assertThat(acceptRoutedHubOrderUseCase).isNotNull();
    }

    @Test
    void legAInbound_withoutCredential_returns401_beforeAnyUseCaseRuns() throws Exception {
        HttpResponse<String> response = postLegA(null);
        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void legAInbound_withUnknownCredential_returns401() throws Exception {
        HttpResponse<String> response = postLegA("no-such-key");
        assertThat(response.statusCode()).isEqualTo(401);
    }

    @Test
    void legAAccept_commitsHubOrderAndAcceptedOutboxRowTogether() throws Exception {
        UUID routingId = prepareGrantedPar();

        HttpResponse<String> response = postLegA("test-par-key", parBody(routingId));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(hubOrders(routingId)).isEqualTo(1);
        assertThat(acceptedOutboxRows(routingId)).isEqualTo(1);
    }

    @Test
    void legAAccept_repeatedWithSameRoutingId_returnsAcceptWithoutSecondOrderOrOutboxRow() throws Exception {
        UUID routingId = prepareGrantedPar();

        HttpResponse<String> first = postLegA("test-par-key", parBody(routingId));
        HttpResponse<String> retry = postLegA("test-par-key", parBody(routingId));

        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(retry.statusCode()).as(retry.body()).isEqualTo(200);
        assertThat(hubOrders(routingId)).isEqualTo(1);
        assertThat(acceptedOutboxRows(routingId)).isEqualTo(1);
    }

    private UUID prepareGrantedPar() throws Exception {
        RoutedClientFixture fixture = new RoutedClientFixture(port);
        fixture.grant("EUR", List.of("3M"), List.of());
        fixture.hubAccounts("LOC-" + RestTestInstitutions.BANKCO_CODE + "-T", "LOC-" + RestTestInstitutions.BANKCO_CODE + "-OC");
        return UUID.randomUUID();
    }

    private int hubOrders(UUID routingId) {
        return jdbc.queryForObject(
                "select count(*) from money_market_order where routing_id = ? and originating_legal_entity_code = 'PAR'",
                Integer.class, routingId);
    }

    private int acceptedOutboxRows(UUID routingId) {
        return jdbc.queryForObject(
                "select count(*) from routing_outcome_outbox where routing_id = ? and outcome_type = 'ACCEPTED'",
                Integer.class, routingId);
    }

    private static String parBody(UUID routingId) {
        return """
                {
                  "routingId": "%s",
                  "portfolioNumber": "PAR-LOC-001",
                  "institutionCode": "%s",
                  "clientCounterpartyAccount": "PAR-BI-T",
                  "originatingExternalOrderReference": "PAR-TEST-%s",
                  "currency": "EUR",
                  "amount": 1000000,
                  "valueDate": "2099-01-01",
                  "orderType": "TERM",
                  "orderOperation": "SUBSCRIPTION",
                  "tenor": "3M"
                }
                """.formatted(routingId, RestTestInstitutions.BANKCO_CODE, routingId);
    }

    private HttpResponse<String> postLegA(String credentialKey, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/cross-org/routed-orders"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (credentialKey != null) {
            builder.header("X-MMX-CrossOrg-Key", credentialKey);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postLegA(String credentialKey) throws Exception {
        // Schema-valid leg-A body (contracts/007 AcceptRoutedOrderRequest) — values are irrelevant
        // here: identity is transport-proven, so the 401 fires before the payload is ever trusted.
        String validBody = """
                {
                  "routingId": "3f2b8c4e-1d5a-4c6b-9e2f-7a8b1c2d3e4f",
                  "portfolioNumber": "CGD-LOC-001",
                  "institutionCode": "BNP",
                  "clientCounterpartyAccount": "CGD-BNP-T",
                  "originatingExternalOrderReference": "CGEG-TEST-0001",
                  "currency": "EUR",
                  "amount": 1000000,
                  "valueDate": "2099-01-01",
                  "orderType": "TERM",
                  "orderOperation": "SUBSCRIPTION",
                  "tenor": "3M"
                }
                """;
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/v1/cross-org/routed-orders"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(validBody));
        if (credentialKey != null) {
            builder.header("X-MMX-CrossOrg-Key", credentialKey);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
