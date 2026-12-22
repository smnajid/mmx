package com.mmx.order.adapter.in.rest.config;

import com.mmx.order.adapter.in.rest.generated.model.OrderDetailsResponse;
import com.mmx.order.adapter.in.rest.generated.model.OrderSummaryResponse;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.OffsetDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Wire shape of the order responses, serialized by a mapper carrying this adapter's customizer. Asserting on
 * the DTO cannot see the difference between an absent key and a null one. That the running application picks
 * the customizer up is asserted over HTTP by {@code RestClientOrdersIntegrationTest}.
 */
@Tag("fast")
class OrderResponseJsonInclusionTest {

    private static final OffsetDateTime SINCE = OffsetDateTime.parse("2026-04-28T21:30:00Z");

    private final JsonMapper mapper = customizedMapper();

    @Test
    void awaitingOrderSummary_carriesBothAwaitingHubFields() {
        JsonNode json = serialize(new OrderSummaryResponse().awaitingHubSince(SINCE).hubResponseOverdueAfter("PT4H"));

        assertCarriesAwaitingHubFields(json);
    }

    @Test
    void awaitingOrderDetails_carriesBothAwaitingHubFields() {
        JsonNode json = serialize(new OrderDetailsResponse().awaitingHubSince(SINCE).hubResponseOverdueAfter("PT4H"));

        assertCarriesAwaitingHubFields(json);
    }

    @Test
    void nonAwaitingOrderSummary_omitsBothAwaitingHubKeys_andKeepsRejectionOriginNull() {
        JsonNode json = serialize(new OrderSummaryResponse());

        assertOmitsAwaitingHubKeys(json);
        // Scoping guard: contract 002 keeps this key present and null. counterparty, institutionCode and
        // handoffStatus are not asserted: 002 says they are omitted when null, though they serialize as null
        // today, and this test must not demand that drift.
        assertPresentAsNull(json, "rejectionOrigin");
    }

    @Test
    void nonAwaitingOrderDetails_omitsBothAwaitingHubKeys_andKeepsTheOtherNullKeys() {
        JsonNode json = serialize(new OrderDetailsResponse());

        assertOmitsAwaitingHubKeys(json);
        // openapi.yaml 002 makes no omit-null claim for counterparty/institutionCode on the detail response.
        // api-v1.md words its omit-null note on them for "JSON responses", so for those two keys this records
        // current behaviour; it does not require it.
        assertPresentAsNull(json, "rejectionOrigin", "counterparty", "institutionCode");
    }

    private static JsonMapper customizedMapper() {
        JsonMapper.Builder builder = JsonMapper.builder();
        new AwaitingHubJsonConfiguration().omitAbsentAwaitingHubFields().customize(builder);
        return builder.build();
    }

    private JsonNode serialize(Object response) {
        return mapper.readTree(mapper.writeValueAsString(response));
    }

    private static void assertCarriesAwaitingHubFields(JsonNode json) {
        assertThat(json.path("awaitingHubSince").asString()).as(json.toString()).isEqualTo("2026-04-28T21:30:00Z");
        assertThat(json.path("hubResponseOverdueAfter").asString()).as(json.toString()).isEqualTo("PT4H");
    }

    private static void assertOmitsAwaitingHubKeys(JsonNode json) {
        assertThat(json.has("awaitingHubSince")).as(json.toString()).isFalse();
        assertThat(json.has("hubResponseOverdueAfter")).as(json.toString()).isFalse();
    }

    private static void assertPresentAsNull(JsonNode json, String... keys) {
        for (String key : keys) {
            assertThat(json.has(key)).as(key + " in " + json).isTrue();
            assertThat(json.get(key).isNull()).as(key + " in " + json).isTrue();
        }
    }
}
