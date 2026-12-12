package com.mmx.order.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mmx.order.MmxApplication;
import com.mmx.order.support.RoutedClientFixture;
import com.mmx.order.support.SharedPostgresTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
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

    RoutedClientFixture fixture;
    String onboardedCode;
    String orderId;

    @BeforeEach
    void routeOneParTermOrder() throws Exception {
        fixture = new RoutedClientFixture(port);
        onboardedCode = fixture.routedBaseline();
        fixture.asParClient();
        HttpResponse<String> created = fixture.post("/api/v1/orders", termJson());
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        orderId = objectMapper.readTree(created.body()).path("orderId").asText();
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
