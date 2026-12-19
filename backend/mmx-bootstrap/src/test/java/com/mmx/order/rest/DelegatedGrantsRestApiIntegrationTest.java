package com.mmx.order.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mmx.order.MmxApplication;
import com.mmx.order.support.RestTestInstitutions;
import com.mmx.order.support.SharedPostgresTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
@Tag("integration")

@SpringBootTest(classes = MmxApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("rest-test")
class DelegatedGrantsRestApiIntegrationTest extends SharedPostgresTestBase {

    private static final String DEMO_TRADER = "demo-trader";

    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @LocalServerPort
    private int port;

    @Test
    void trader_createsAndListsGrant() throws Exception {
        reScopeToLocTrader();

        String createJson =
                """
                {
                  "hubInstitutionCode": "%s",
                  "clientLegalEntityCode": "PAR",
                  "currency": "EUR",
                  "enabledTenors": ["3M"],
                  "enabledNoticePeriods": []
                }
                """
                        .formatted(RestTestInstitutions.BANKCO_CODE);

        HttpResponse<String> created = postJson("/api/v1/settings/delegated-grants", createJson, DEMO_TRADER);
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode body = objectMapper.readTree(created.body());
        assertThat(body.path("hubInstitutionCode").asText()).isEqualTo(RestTestInstitutions.BANKCO_CODE);
        assertThat(body.path("clientLegalEntityCode").asText()).isEqualTo("PAR");
        assertThat(body.path("active").asBoolean()).isTrue();

        HttpResponse<String> list = get("/api/v1/settings/delegated-grants", DEMO_TRADER);
        assertThat(list.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(list.body())).isNotEmpty();
    }

    @Test
    void clientRepresentative_grantCrud_returns403() throws Exception {
        reScopeToParClient();

        HttpResponse<String> list = get("/api/v1/settings/delegated-grants", DEMO_TRADER);
        assertThat(list.statusCode()).isEqualTo(403);

        String createJson =
                """
                {
                  "hubInstitutionCode": "%s",
                  "clientLegalEntityCode": "PAR",
                  "currency": "EUR",
                  "enabledTenors": ["3M"],
                  "enabledNoticePeriods": []
                }
                """
                        .formatted(RestTestInstitutions.BANKCO_CODE);
        HttpResponse<String> created = postJson("/api/v1/settings/delegated-grants", createJson, DEMO_TRADER);
        assertThat(created.statusCode()).isEqualTo(403);
    }

    @Test
    void trader_listsHubTradingClients_crossOrgIncluded_inCodeOrder() throws Exception {
        reScopeToLocTrader();

        HttpResponse<String> res = get("/api/v1/settings/delegated-grants/trading-clients", DEMO_TRADER);

        assertThat(res.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(res.body());
        assertThat(body).hasSize(2);
        assertThat(body.get(0).path("legalEntityCode").asText()).isEqualTo("CGD");
        assertThat(body.get(0).path("organisationCode").asText()).isEqualTo("CGEG");
        assertThat(body.get(1).path("legalEntityCode").asText()).isEqualTo("PAR");
        assertThat(body.get(1).path("organisationCode").asText()).isEqualTo("LODH");
    }

    @Test
    void clientRepresentative_listHubTradingClients_returns403() throws Exception {
        reScopeToParClient();

        assertThat(get("/api/v1/settings/delegated-grants/trading-clients", DEMO_TRADER).statusCode())
                .isEqualTo(403);
    }

    @Test
    void trader_createForNonClient_returns400ValidationErrorAndPersistsNothing() throws Exception {
        reScopeToLocTrader();

        HttpResponse<String> created = postJson("/api/v1/settings/delegated-grants", grantJson("SIN"), DEMO_TRADER);

        assertThat(created.statusCode()).isEqualTo(400);
        assertThat(objectMapper.readTree(created.body()).path("error").asText()).isEqualTo("VALIDATION_ERROR");
        assertThat(objectMapper.readTree(created.body()).path("message").asText())
                .isEqualTo("clientLegalEntityCode SIN is not a TradingClient of TradingHub LOC");
        HttpResponse<String> fetched =
                get(
                        "/api/v1/settings/delegated-grants/" + RestTestInstitutions.BANKCO_CODE + "/SIN/EUR",
                        DEMO_TRADER);
        assertThat(fetched.statusCode()).isEqualTo(404);
    }

    /** Key (BI-01, CGD, EUR) is created by no other test class on the shared DB (PAR is used elsewhere). */
    @Test
    void trader_createForCrossOrgClientCgd_returns201() throws Exception {
        reScopeToLocTrader();

        HttpResponse<String> created = postJson("/api/v1/settings/delegated-grants", grantJson("CGD"), DEMO_TRADER);

        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(objectMapper.readTree(created.body()).path("clientLegalEntityCode").asText()).isEqualTo("CGD");
    }

    private static String grantJson(String clientCode) {
        return """
                {
                  "hubInstitutionCode": "%s",
                  "clientLegalEntityCode": "%s",
                  "currency": "EUR",
                  "enabledTenors": ["3M"],
                  "enabledNoticePeriods": []
                }
                """
                .formatted(RestTestInstitutions.BANKCO_CODE, clientCode);
    }

    private void reScopeToLocTrader() throws Exception {
        HttpRequest request =
                HttpRequest.newBuilder(baseUri("/api/v1/session/scope"))
                        .timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/json")
                        .header("X-User-Id", DEMO_TRADER)
                        .POST(
                                HttpRequest.BodyPublishers.ofString(
                                        """
                                        {"legalEntityCode":"LOC","role":"TRADER"}
                                        """,
                                        StandardCharsets.UTF_8))
                        .build();
        HttpResponse<String> res = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(res.statusCode()).isEqualTo(200);
    }

    private void reScopeToParClient() throws Exception {
        HttpRequest request =
                HttpRequest.newBuilder(baseUri("/api/v1/session/scope"))
                        .timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/json")
                        .header("X-User-Id", DEMO_TRADER)
                        .POST(
                                HttpRequest.BodyPublishers.ofString(
                                        """
                                        {"legalEntityCode":"PAR","role":"CLIENT_REPRESENTATIVE"}
                                        """,
                                        StandardCharsets.UTF_8))
                        .build();
        HttpResponse<String> res = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertThat(res.statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> postJson(String path, String json, String userId) throws Exception {
        HttpRequest request =
                HttpRequest.newBuilder(baseUri(path))
                        .timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/json")
                        .header("X-User-Id", userId)
                        .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                        .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String path, String userId) throws Exception {
        HttpRequest request =
                HttpRequest.newBuilder(baseUri(path))
                        .timeout(Duration.ofSeconds(30))
                        .header("X-User-Id", userId)
                        .GET()
                        .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI baseUri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
