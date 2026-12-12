package com.mmx.order.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mmx.order.MmxApplication;
import com.mmx.order.support.RoutedClientFixture;
import com.mmx.order.support.SharedPostgresTestBase;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/** LODH (hub) context: held scopes are limited to the deployment Organisation; foreign scopes are refused. */
@Tag("integration")
@SpringBootTest(classes = MmxApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("rest-test")
class RestSessionScopesIntegrationTest extends SharedPostgresTestBase {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @LocalServerPort
    private int port;

    @Test
    void lodhContext_listsLocTraderAndParClientRepresentative_only() throws Exception {
        RoutedClientFixture fixture = new RoutedClientFixture(port);
        fixture.asLocTrader();

        HttpResponse<String> res = fixture.get("/api/v1/session/scopes");

        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(res.body());
        assertThat(body.path("heldScopes")).hasSize(2);
        assertThat(body.path("heldScopes").get(0).path("legalEntityCode").asText()).isEqualTo("LOC");
        assertThat(body.path("heldScopes").get(0).path("role").asText()).isEqualTo("TRADER");
        assertThat(body.path("heldScopes").get(1).path("legalEntityCode").asText()).isEqualTo("PAR");
        assertThat(body.path("heldScopes").get(1).path("role").asText()).isEqualTo("CLIENT_REPRESENTATIVE");
        assertThat(body.path("activeScope").path("legalEntityCode").asText()).isEqualTo("LOC");
        assertThat(body.path("activeScope").path("role").asText()).isEqualTo("TRADER");
    }

    @Test
    void reScopeToHeldForeignOrganisationScope_isForbidden_andActiveScopeUnchanged() throws Exception {
        RoutedClientFixture fixture = new RoutedClientFixture(port);
        fixture.asLocTrader();

        HttpResponse<String> res =
                fixture.post("/api/v1/session/scope", "{\"legalEntityCode\":\"CGD\",\"role\":\"CLIENT_REPRESENTATIVE\"}");

        assertThat(res.statusCode()).isEqualTo(403);
        JsonNode body = objectMapper.readTree(fixture.get("/api/v1/session/scopes").body());
        assertThat(body.path("activeScope").path("legalEntityCode").asText()).isEqualTo("LOC");
    }
}
