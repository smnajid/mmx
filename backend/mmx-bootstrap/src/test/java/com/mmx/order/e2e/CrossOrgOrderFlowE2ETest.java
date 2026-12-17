package com.mmx.order.e2e;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mmx.order.MmxApplication;
import com.mmx.order.support.SharedKafkaTestBroker;
import com.mmx.order.support.SharedPostgresTestBase;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * End-to-end cross-Organisation order flow over two real deployments in one JVM:
 * <b>CGEG</b> (TradingClient CGD, {@code role=client}, thin: reference data read live from the hub) and
 * <b>LODH</b> (TradingHub LOC, {@code role=hub}), each on its own database, joined by real HTTP (leg A and
 * the cross-org reference reads) and a real Kafka topic (leg B).
 *
 * <ol>
 *   <li>LODH reference data: managed EUR, a hub institution with LOC counterparty accounts, a delegated
 *       grant to CGD for EUR/3M, and a Term rate sheet.</li>
 *   <li>CGEG onboarding: CGD onboards the granted institution with its own accounts and switches on EUR/3M.</li>
 *   <li>PM order creation on CGEG through the order-creation (completion) API: currency, tenor and the
 *       counterparty with its rate all come from LODH's rates.</li>
 *   <li>Intake on CGEG → leg A → client-side {@code ROUTED}, hub-side order on the LODH desk.</li>
 *   <li>LODH trader assigns and executes → leg B → client-side order {@code EXECUTED} on CGEG.</li>
 * </ol>
 *
 * <p>Isolation: dedicated databases in the shared Postgres container and a per-run leg-B topic on the
 * shared Kafka broker. Neither deployment activates {@code rest-test} (its seeders assume a single hub);
 * both start from the Flyway-seeded demo topology, exactly like {@code ./mmx-cross-org-start.sh}.
 *
 * <p>Specs: {@code order-routing} (thin remote client, leg A, leg B), {@code pm-order-creation-options}.
 */
@Tag("e2e")
class CrossOrgOrderFlowE2ETest {

    private static final String USER = "demo-trader";
    private static final String CREDENTIAL = "e2e-cgeg-key";
    private static final String CURRENCY = "EUR";
    private static final String TENOR = "3M";
    private static final double HUB_RATE = 3.55;
    private static final String HUB_PORTFOLIO = "CGD-LOC-001";
    private static final double AMOUNT = 1_000_000;

    private static final String RUN = Long.toString(System.nanoTime());
    private static final String OUTCOME_TOPIC = "mmx.routed-order-outcome.E2E" + RUN;

    private static HttpServer identityStub;
    private static ConfigurableApplicationContext lodh;
    private static ConfigurableApplicationContext cgeg;
    private static String lodhUrl;
    private static String cgegUrl;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper json = new ObjectMapper();

    @BeforeAll
    static void startBothDeployments() throws Exception {
        PostgreSQLContainer<?> pg = SharedPostgresTestBase.postgres();
        String lodhDb = "e2e_lodh_" + RUN;
        String cgegDb = "e2e_cgeg_" + RUN;
        createDatabases(pg, lodhDb, cgegDb);
        identityStub = startIdentityStub();

        lodh = boot(pg, lodhDb, List.of(
                "mmx.organisation.code=LODH",
                "mmx.backoffice.kafka.topic=mmx.order.executed.E2E-LODH" + RUN,
                "mmx.cross-org.role=hub",
                "mmx.cross-org.hub-legal-entity-code=LOC",
                "mmx.cross-org.outcome-topic=" + OUTCOME_TOPIC,
                "mmx.cross-org.credentials." + CREDENTIAL + "=CGD",
                "mmx.routing-outcome.outbox.relay-enabled=true",
                "mmx.routing-outcome.outbox.poll-interval-ms=100"));
        lodhUrl = baseUrl(lodh);

        cgeg = boot(pg, cgegDb, List.of(
                "mmx.organisation.code=CGEG",
                "mmx.backoffice.kafka.topic=mmx.order.executed.E2E-CGEG" + RUN,
                "mmx.cross-org.role=client",
                "mmx.cross-org.own-legal-entity-codes=CGD",
                "mmx.cross-org.reference-data-remote=true",
                "mmx.cross-org.remote-routing-gateway.base-url=" + lodhUrl,
                "mmx.cross-org.remote-routing-gateway.credential-key=" + CREDENTIAL,
                "mmx.cross-org.external-identity.base-url=http://localhost:" + identityStub.getAddress().getPort(),
                "mmx.cross-org.outcome-topic=" + OUTCOME_TOPIC,
                "mmx.cross-org.dead-letter-topic=" + OUTCOME_TOPIC + ".dlq.CGEG",
                "mmx.cross-org.consumer-enabled=true",
                "mmx.cross-org.consumer-group=e2e-cgeg-" + RUN,
                "mmx.cross-org.retry.max-attempts=3",
                "mmx.cross-org.retry.initial-backoff-ms=200",
                "mmx.cross-org.retry.failure-threshold=5",
                "mmx.cross-org.retry.recovery-duration-ms=30000"));
        cgegUrl = baseUrl(cgeg);
    }

    @AfterAll
    static void stopBothDeployments() {
        if (cgeg != null) {
            cgeg.close();
        }
        if (lodh != null) {
            lodh.close();
        }
        if (identityStub != null) {
            identityStub.stop(0);
        }
    }

    @Test
    void cgegOrder_builtFromLiveHubOptions_isRoutedToLodh_executed_andExecutionFlowsBackToCgeg() throws Exception {
        // ── 1. LODH reference data (hub-owned) ───────────────────────────────────
        scope(lodhUrl, "LOC", "TRADER");
        expect(call(lodhUrl, "POST", "/api/v1/settings/currencies", """
                {"code":"EUR","minSubscriptionAmount":100000,"minIncreaseDecreaseAmount":10000,
                 "enabledTenors":["1W","1M","3M","6M"],"enabledNoticePeriods":["24H","48H"]}
                """), 200, 201);
        String hubInstitution = body(expect(call(lodhUrl, "POST", "/api/v1/settings/institutions",
                "{\"displayName\":\"E2E Bank\"}"), 200, 201)).path("institutionCode").asText();
        expect(call(lodhUrl, "PUT", "/api/v1/settings/institutions/" + hubInstitution + "/counterparty-accounts",
                "{\"termCounterpartyAccount\":\"LOC-E2E-T\",\"onCallCounterpartyAccount\":\"LOC-E2E-OC\"}"), 200);
        expect(call(lodhUrl, "POST", "/api/v1/settings/delegated-grants", """
                {"hubInstitutionCode":"%s","clientLegalEntityCode":"CGD","currency":"EUR",
                 "enabledTenors":["3M"],"enabledNoticePeriods":[]}
                """.formatted(hubInstitution)), 200, 201);
        LocalDate tradingDate = LocalDate.now();
        expect(uploadTermRates(lodhUrl, """
                tradingDate,institutionCode,currency,tenor,rate
                %s,%s,EUR,3M,%s
                %s,%s,EUR,1M,2.10
                """.formatted(tradingDate, hubInstitution, HUB_RATE, tradingDate, hubInstitution)), 200);

        // ── 2. CGEG onboarding (client-owned) ────────────────────────────────────
        scope(cgegUrl, "CGD", "CLIENT_REPRESENTATIVE");
        String clientInstitution = body(expect(call(cgegUrl, "POST", "/api/v1/settings/institutions", """
                {"hubInstitutionCode":"%s","termCounterpartyAccount":"CGD-E2E-T","onCallCounterpartyAccount":"CGD-E2E-OC"}
                """.formatted(hubInstitution)), 200, 201)).path("institutionCode").asText();
        expect(call(cgegUrl, "PUT", "/api/v1/settings/institutions/" + clientInstitution + "/enablement/EUR",
                "{\"enabledTenors\":[\"3M\"],\"enabledNoticePeriods\":[]}"), 200);

        // ── 3. Order-creation (completion) API on CGEG: options come from LODH's rates ──
        JsonNode currencies = body(expect(call(cgegUrl, "GET", "/api/v1/order-creation/term/currencies?legalEntityCode=CGD", null), 200));
        assertThat(texts(currencies.path("currencies"))).contains(CURRENCY);

        JsonNode tenors = body(expect(call(cgegUrl, "GET",
                "/api/v1/order-creation/term/tenors?legalEntityCode=CGD&currency=" + CURRENCY, null), 200));
        // Tenors are bounded by the client's effective enablement (grant + enablement = 3M only), even
        // though the hub also holds a 1M rate.
        assertThat(texts(tenors.path("tenors"))).contains(TENOR).doesNotContain("1M");

        JsonNode counterparties = body(expect(call(cgegUrl, "GET",
                "/api/v1/order-creation/term/counterparties?legalEntityCode=CGD&currency=" + CURRENCY
                        + "&tenor=" + TENOR, null), 200)).path("counterparties");
        assertThat(counterparties).as("CGD's onboarded institution, priced by LODH").hasSize(1);
        JsonNode counterparty = counterparties.get(0);
        assertThat(counterparty.path("institutionCode").asText()).isEqualTo(clientInstitution);
        assertThat(counterparty.path("rate").asDouble()).isEqualTo(HUB_RATE);
        assertThat(counterparty.path("rateDate").asText()).isEqualTo(tradingDate.toString());

        // ── 4. Intake on CGEG with the chosen options → leg A ────────────────────
        String externalRef = "CGEG-E2E-" + RUN;
        LocalDate valueDate = LocalDate.now().plusDays(2);
        JsonNode intake = body(expect(call(cgegUrl, "POST", "/api/v1/orders", """
                {"externalOrderReference":"%s","legalEntityCode":"CGD","orderType":"TERM",
                 "orderOperation":"SUBSCRIPTION","portfolioNumber":"CGD-PM-E2E","currency":"%s",
                 "amount":%s,"valueDate":"%s","institutionCode":"%s","tenor":"%s"}
                """.formatted(externalRef, CURRENCY, (long) AMOUNT, valueDate,
                counterparty.path("institutionCode").asText(), TENOR)), 200, 201));
        String clientOrderId = intake.path("orderId").asText();
        assertThat(intake.path("status").asText()).as("leg A accepted by LODH").isEqualTo("ROUTED");

        assertThat(clientListStatus(clientOrderId)).as("client order view after intake").isEqualTo("ROUTED");

        // ── 5. LODH desk: the hub-side order is received, assigned and executed ──
        scope(lodhUrl, "LOC", "TRADER");
        JsonNode hubOrder = await().atMost(Duration.ofSeconds(10)).until(
                () -> receivedHubOrder(valueDate), node -> node != null);
        assertThat(hubOrder.path("institutionCode").asText()).isEqualTo(hubInstitution);
        assertThat(hubOrder.path("portfolioNumber").asText()).isEqualTo(HUB_PORTFOLIO);
        String hubOrderId = hubOrder.path("orderId").asText();

        expect(call(lodhUrl, "POST", "/api/v1/orders/" + hubOrderId + "/assign", null), 200);
        expect(call(lodhUrl, "POST", "/api/v1/orders/" + hubOrderId + "/execute",
                "{\"executedRate\":" + HUB_RATE + "}"), 200);

        // ── 6. Leg B: the execution flows back to CGEG over Kafka ────────────────
        scope(cgegUrl, "CGD", "CLIENT_REPRESENTATIVE");
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            JsonNode clientOrder = body(expect(call(cgegUrl, "GET", "/api/v1/orders/" + clientOrderId, null), 200));
            assertThat(clientOrder.path("status").asText()).isEqualTo("EXECUTED");
        });
        assertThat(clientListStatus(clientOrderId)).as("client order view after leg B").isEqualTo("EXECUTED");
        assertThat(clientListRow(clientOrderId).path("executedRate").asDouble()).isEqualTo(HUB_RATE);
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    /** Status of the order in CGEG's client order view ({@code GET /orders/client?orderType=TERM}). */
    private String clientListStatus(String orderId) throws Exception {
        JsonNode row = clientListRow(orderId);
        return row == null ? null : row.path("status").asText();
    }

    private JsonNode clientListRow(String orderId) throws Exception {
        scope(cgegUrl, "CGD", "CLIENT_REPRESENTATIVE");
        JsonNode page = body(expect(call(cgegUrl, "GET", "/api/v1/orders/client?orderType=TERM", null), 200));
        for (JsonNode row : page.path("content")) {
            if (orderId.equals(row.path("orderId").asText())) {
                return row;
            }
        }
        return null;
    }

    /**
     * The hub-side order of this run. Order summaries carry no routing correlation field, but LODH's
     * database is dedicated to this test, so hub portfolio + amount + value date identify it.
     */
    private JsonNode receivedHubOrder(LocalDate valueDate) throws Exception {
        JsonNode page = body(expect(call(lodhUrl, "GET", "/api/v1/orders/term/received?receivedView=ALL", null), 200));
        JsonNode items = page.has("items") ? page.path("items") : page.has("content") ? page.path("content") : page;
        for (JsonNode item : items) {
            if (HUB_PORTFOLIO.equals(item.path("portfolioNumber").asText())
                    && item.path("amount").asDouble() == AMOUNT
                    && valueDate.toString().equals(item.path("valueDate").asText())) {
                return item;
            }
        }
        return null;
    }

    private void scope(String baseUrl, String legalEntityCode, String role) throws Exception {
        expect(call(baseUrl, "POST", "/api/v1/session/scope",
                "{\"legalEntityCode\":\"%s\",\"role\":\"%s\"}".formatted(legalEntityCode, role)), 200);
    }

    private HttpResponse<String> call(String baseUrl, String method, String path, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30))
                .header("X-User-Id", USER)
                .header("Content-Type", "application/json");
        request.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> uploadTermRates(String baseUrl, String csv) throws Exception {
        String boundary = "e2e-" + UUID.randomUUID();
        String multipart = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"rates.csv\"\r\n"
                + "Content-Type: text/csv\r\n\r\n"
                + csv.stripIndent().strip() + "\r\n"
                + "--" + boundary + "--\r\n";
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/v1/settings/term-rates/upload"))
                .timeout(Duration.ofSeconds(30))
                .header("X-User-Id", USER)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(multipart, StandardCharsets.UTF_8))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static HttpResponse<String> expect(HttpResponse<String> response, Integer... statuses) {
        assertThat(response.statusCode())
                .as("%s %s → %s", response.request().method(), response.request().uri(), response.body())
                .isIn((Object[]) statuses);
        return response;
    }

    private JsonNode body(HttpResponse<String> response) throws IOException {
        return json.readTree(response.body());
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asText()));
        return values;
    }

    private static ConfigurableApplicationContext boot(
            PostgreSQLContainer<?> pg, String database, List<String> deploymentProperties) {
        List<String> properties = new ArrayList<>(List.of(
                "server.port=0",
                "spring.jmx.enabled=false",
                "spring.datasource.url=" + jdbcUrl(pg, database),
                "spring.datasource.username=" + pg.getUsername(),
                "spring.datasource.password=" + pg.getPassword(),
                "spring.kafka.bootstrap-servers=" + SharedKafkaTestBroker.bootstrapServers(),
                // Only leg B is under test: keep the other outbox relays quiet.
                "mmx.backoffice.outbox.relay-enabled=false",
                "mmx.oncall.outbox.relay-enabled=false",
                "mmx.institution.outbox.relay-enabled=false"));
        properties.addAll(deploymentProperties);
        // Command-line args, not builder defaults: they must override application.yml (port 8080, mmx DB).
        return new SpringApplicationBuilder(MmxApplication.class)
                .run(properties.stream().map(property -> "--" + property).toArray(String[]::new));
    }

    private static String baseUrl(ConfigurableApplicationContext context) {
        return "http://localhost:" + context.getEnvironment().getProperty("local.server.port");
    }

    private static String jdbcUrl(PostgreSQLContainer<?> pg, String database) {
        return "jdbc:postgresql://" + pg.getHost() + ":" + pg.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT)
                + "/" + database;
    }

    private static void createDatabases(PostgreSQLContainer<?> pg, String... databases) throws Exception {
        try (Connection connection = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
                Statement statement = connection.createStatement()) {
            for (String database : databases) {
                statement.execute("CREATE DATABASE " + database);
            }
        }
    }

    /** The external identity system CGEG resolves the hub-side global account against before leg A. */
    private static HttpServer startIdentityStub() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/identity/resolve", exchange -> reply(exchange,
                "{\"hubPortfolioNumber\":\"" + HUB_PORTFOLIO + "\"}"));
        server.start();
        return server;
    }

    private static void reply(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
