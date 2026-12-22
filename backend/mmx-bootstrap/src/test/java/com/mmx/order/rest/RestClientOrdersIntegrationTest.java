package com.mmx.order.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mmx.order.MmxApplication;
import com.mmx.order.support.RestTestInstitutions;
import com.mmx.order.support.RoutedClientFixture;
import com.mmx.order.support.SharedPostgresTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Client order view and server-side desk role enforcement (spec client-order-view / user-identity-and-scoping). */
@Tag("integration")
@SpringBootTest(classes = MmxApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("rest-test")
class RestClientOrdersIntegrationTest extends SharedPostgresTestBase {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    RoutedClientFixture fixture;
    String onboardedCode;
    String orderId;

    @BeforeEach
    void routeOneParTermOrder() throws Exception {
        fixture = new RoutedClientFixture(port);
        onboardedCode = fixture.routedBaseline();
        orderId = routeParTermOrder();
    }

    @Test
    void parClientRep_listsItsRoutedTermOrder_andStatusFilterApplies() throws Exception {
        fixture.asParClient();

        assertThat(ids(fixture.get("/api/v1/orders/client?orderType=TERM"))).contains(orderId);
        assertThat(ids(fixture.get("/api/v1/orders/client?orderType=TERM&status=ROUTED&status=EXECUTED")))
                .contains(orderId);
        assertThat(ids(fixture.get("/api/v1/orders/client?orderType=TERM&status=EXECUTED"))).doesNotContain(orderId);
        assertThat(ids(fixture.get("/api/v1/orders/client?orderType=ON_CALL"))).doesNotContain(orderId);
    }

    @Test
    void locTrader_getsForbiddenOnClientList() throws Exception {
        fixture.asLocTrader();

        assertThat(fixture.get("/api/v1/orders/client?orderType=TERM").statusCode()).isEqualTo(403);
    }

    @Test
    void parClientRep_isForbiddenOnDeskEndpoints_butCanReadItsOwnOrder() throws Exception {
        fixture.asParClient();
        String statusBefore = statusOf(fixture.get("/api/v1/orders/" + orderId));

        assertThat(fixture.get("/api/v1/orders/term/received").statusCode()).isEqualTo(403);
        assertThat(fixture.post("/api/v1/orders/" + orderId + "/execute", "{\"executedRate\":3.5}").statusCode())
                .isEqualTo(403);
        HttpResponse<String> after = fixture.get("/api/v1/orders/" + orderId);
        assertThat(after.statusCode()).isEqualTo(200);
        assertThat(statusOf(after)).as("order unchanged after forbidden execute").isEqualTo(statusBefore);
    }

    @Test
    void parClientRep_isForbiddenOnUpdate() throws Exception {
        fixture.asParClient();

        assertThat(fixture.send("PUT", "/api/v1/orders/" + orderId, "{\"amount\":2000000.00}").statusCode())
                .isEqualTo(403);
    }

    @Test
    void clientList_carriesTheAwaitingHubFields_onARoutedOrder_andNeitherOnAnExecutedOne() throws Exception {
        String executedId = routeParTermOrder();
        executeAtHub(executedId);
        fixture.asParClient();

        HttpResponse<String> list = fixture.get("/api/v1/orders/client?orderType=TERM&size=100");

        JsonNode routed = entry(list, orderId);
        assertThat(routed.path("status").asText()).isEqualTo("ROUTED");
        assertThat(routed.path("awaitingHubSince").asText())
                .as(routed.toString())
                .isEqualTo(routed.path("createdAt").asText());
        assertThat(routed.path("hubResponseOverdueAfter").asText()).as(routed.toString()).isEqualTo("PT4H");
        JsonNode executed = entry(list, executedId);
        assertThat(executed.path("status").asText()).isEqualTo("EXECUTED");
        assertNoAwaitingHubKeys(executed);
    }

    @Test
    void deskQueue_carriesNeitherAwaitingHubField_evenOnTheHubSideRecordOfARoutedOrder() throws Exception {
        String hubOrderId = hubOrderIdOf(orderId);
        fixture.asLocTrader();

        HttpResponse<String> queue = fixture.get("/api/v1/orders/term/received?receivedView=ALL&size=100");

        assertThat(ids(queue)).contains(hubOrderId);
        for (JsonNode listed : objectMapper.readTree(queue.body()).path("content")) {
            assertNoAwaitingHubKeys(listed);
        }
    }

    /** Places a PAR Term Subscription, routed to LOC; returns the client-side order id. */
    private String routeParTermOrder() throws Exception {
        fixture.asParClient();
        HttpResponse<String> created = fixture.post("/api/v1/orders", termJson());
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        return objectMapper.readTree(created.body()).path("orderId").asText();
    }

    private void executeAtHub(String clientOrderId) throws Exception {
        String hubOrderId = hubOrderIdOf(clientOrderId);
        fixture.asLocTrader();
        assertThat(fixture.post("/api/v1/orders/" + hubOrderId + "/assign", "").statusCode()).isEqualTo(200);
        HttpResponse<String> executed =
                fixture.post("/api/v1/orders/" + hubOrderId + "/execute", RestTestInstitutions.bankCoExecuteJson(2.9));
        assertThat(executed.statusCode()).as(executed.body()).isEqualTo(200);
    }

    /** The hub-side record sharing the client-side order's routing id. */
    private String hubOrderIdOf(String clientOrderId) {
        return jdbcTemplate.queryForObject(
                "SELECT h.id::text FROM money_market_order h JOIN money_market_order c ON c.routing_id = h.routing_id "
                        + "WHERE c.id = ?::uuid AND h.originating_legal_entity_code IS NOT NULL",
                String.class,
                clientOrderId);
    }

    private JsonNode entry(HttpResponse<String> res, String id) throws Exception {
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        for (JsonNode n : objectMapper.readTree(res.body()).path("content")) {
            if (id.equals(n.path("orderId").asText())) {
                return n;
            }
        }
        throw new AssertionError("order " + id + " not listed: " + res.body());
    }

    /** Omit-null serialization: the keys are absent from the JSON, not present with a null value. */
    private static void assertNoAwaitingHubKeys(JsonNode order) {
        assertThat(order.has("awaitingHubSince")).as(order.toString()).isFalse();
        assertThat(order.has("hubResponseOverdueAfter")).as(order.toString()).isFalse();
    }

    private String statusOf(HttpResponse<String> res) throws Exception {
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        String status = objectMapper.readTree(res.body()).path("status").asText();
        assertThat(status).isNotBlank();
        return status;
    }

    private List<String> ids(HttpResponse<String> res) throws Exception {
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        List<String> ids = new ArrayList<>();
        for (JsonNode n : objectMapper.readTree(res.body()).path("content")) {
            ids.add(n.path("orderId").asText());
        }
        return ids;
    }

    private String termJson() {
        return """
                {
                  "externalOrderReference": "IT-CLIENTVIEW-%s",
                  "legalEntityCode": "PAR",
                  "orderType": "TERM",
                  "orderOperation": "SUBSCRIPTION",
                  "portfolioNumber": "PAR-PM-77",
                  "currency": "EUR",
                  "amount": 1000000.00,
                  "valueDate": "%s",
                  "minimumRate": 2.5,
                  "tenor": "3M",
                  "institutionCode": "%s"
                }
                """
                .formatted(System.nanoTime(), LocalDate.now().plusDays(10), onboardedCode);
    }
}
