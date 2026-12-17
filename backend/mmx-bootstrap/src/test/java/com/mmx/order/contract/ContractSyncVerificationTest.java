package com.mmx.order.contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lightweight unit checks that OpenAPI and AsyncAPI contract specimens stay in sync
 * with golden fixtures and codegen output. No Spring context, no Testcontainers.
 *
 * <ul>
 *   <li>AsyncAPI ↔ canonical JSON Schema: required fields and property keys must match.</li>
 *   <li>OpenAPI codegen: generated {@code OrderSummaryResponse} must expose {@code handoffStatus}
 *       and the generated {@code HandoffStatus} enum must declare all three contract values.</li>
 * </ul>
 */
@Tag("integration")
class ContractSyncVerificationTest {

    private static final String ASYNCAPI_CONTRACT_RELATIVE =
            "../../contracts/002-trader-orders-views/asyncapi.yaml";

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void asyncApiOrderExecutedV1_payloadRef_pointsAtCanonicalSchemaFile() throws Exception {
        assertAsyncApiMessagePayloadRef("OrderExecutedV1", "./schemas/OrderExecutedV1.json");
    }

    @Test
    void asyncApiOnCallRateUpdatedV1_payloadRef_pointsAtCanonicalSchemaFile() throws Exception {
        assertAsyncApiMessagePayloadRef("OnCallRateUpdatedV1", "./schemas/OnCallRateUpdatedV1.json");
    }

    @Test
    void asyncApiOnCallRateCanceledV1_payloadRef_pointsAtCanonicalSchemaFile() throws Exception {
        assertAsyncApiMessagePayloadRef("OnCallRateCanceledV1", "./schemas/OnCallRateCanceledV1.json");
    }

    @Test
    void asyncApiOrderExecutedV1_classpathSchemaRequired_matchesCanonicalFile() throws Exception {
        assertClasspathSchemaMatchesCanonicalFile("OrderExecutedV1.json");
    }

    @Test
    void asyncApiOnCallRateUpdatedV1_classpathSchemaRequired_matchesCanonicalFile() throws Exception {
        assertClasspathSchemaMatchesCanonicalFile("OnCallRateUpdatedV1.json");
    }

    @Test
    void asyncApiOnCallRateCanceledV1_classpathSchemaRequired_matchesCanonicalFile() throws Exception {
        assertClasspathSchemaMatchesCanonicalFile("OnCallRateCanceledV1.json");
    }

    @Test
    void asyncApiOrderExecutedV1_classpathSchemaProperties_matchesCanonicalFile() throws Exception {
        assertClasspathSchemaPropertiesMatchCanonicalFile("OrderExecutedV1.json");
    }

    @Test
    void asyncApiOnCallRateUpdatedV1_classpathSchemaProperties_matchesCanonicalFile() throws Exception {
        assertClasspathSchemaPropertiesMatchCanonicalFile("OnCallRateUpdatedV1.json");
    }

    @Test
    void asyncApiOnCallRateCanceledV1_classpathSchemaProperties_matchesCanonicalFile() throws Exception {
        assertClasspathSchemaPropertiesMatchCanonicalFile("OnCallRateCanceledV1.json");
    }

    @Test
    void asyncApiRoutingOutcomeV1_payloadRef_pointsAtCanonicalSchemaFile() throws Exception {
        assertCrossOrgAsyncApiMessagePayloadRef("RoutingOutcomeV1", "./schemas/RoutingOutcomeV1.json");
    }

    @Test
    void asyncApiRoutingOutcomeV1_canonicalSchema_hasRequiredDiscriminatorFields() throws Exception {
        Path schemaPath = resolveCrossOrgSchemaPath("RoutingOutcomeV1.json");
        JsonNode schema = JSON.readTree(Files.readString(schemaPath));

        Set<String> required = new HashSet<>();
        schema.path("required").forEach(n -> required.add(n.asText()));

        assertThat(required)
                .as("RoutingOutcomeV1 schema must require eventType, outcomeType, originatingLegalEntityCode, routingId, occurredAt")
                .containsExactlyInAnyOrder(
                        "eventType", "outcomeType", "originatingLegalEntityCode", "routingId", "occurredAt");
    }

    @Test
    void asyncApiRoutingOutcomeV1_canonicalSchema_outcomeTypeEnum_isBackwardCompatible() throws Exception {
        Path schemaPath = resolveCrossOrgSchemaPath("RoutingOutcomeV1.json");
        JsonNode schema = JSON.readTree(Files.readString(schemaPath));

        Set<String> outcomeValues = new HashSet<>();
        schema.path("properties").path("outcomeType").path("enum").forEach(n -> outcomeValues.add(n.asText()));

        assertThat(outcomeValues)
                .as("RoutingOutcomeV1 outcomeType enum must be the original four values (backward-compatible)")
                .containsExactlyInAnyOrder("ACCEPTED", "EXECUTED", "CANCELLED", "REJECTED");
    }

    @Test
    void openApiCodegen_orderSummaryResponse_exposesHandoffStatusGetter() throws Exception {
        Class<?> responseClass = Class.forName(
                "com.mmx.order.adapter.in.rest.generated.model.OrderSummaryResponse");
        java.lang.reflect.Method getter = responseClass.getMethod("getHandoffStatus");
        assertThat(getter)
                .as("OrderSummaryResponse generated by OpenAPI codegen must have getHandoffStatus()")
                .isNotNull();
    }

    @Test
    void openApiCodegen_handoffStatus_declaresExactContractEnumValues() throws Exception {
        Class<?> handoffStatusClass = Class.forName(
                "com.mmx.order.adapter.in.rest.generated.model.HandoffStatus");
        assertThat(handoffStatusClass.isEnum())
                .as("HandoffStatus generated by OpenAPI codegen must be an enum")
                .isTrue();

        Set<String> enumConstants = new HashSet<>();
        for (Object constant : handoffStatusClass.getEnumConstants()) {
            enumConstants.add(((Enum<?>) constant).name());
        }
        assertThat(enumConstants)
                .as("HandoffStatus enum must declare exactly PENDING, PUBLISHED, FAILED per OpenAPI contract")
                .containsExactlyInAnyOrder("PENDING", "PUBLISHED", "FAILED");
    }

    @Test
    @SuppressWarnings("unchecked")
    void asyncApiRoutedOrderOutcomeDeadLetter_channel_declaresAddressAndBothParameters() throws Exception {
        Map<String, Object> channel = deadLetterChannel(loadCrossOrgAsyncApiYaml());

        Map<String, Object> parameters = (Map<String, Object>) channel.get("parameters");
        assertThat(parameters)
                .as("dead-letter channel must declare both address parameters")
                .isNotNull()
                .containsOnlyKeys("hubOrgCode", "consumerOrgCode");
    }

    @Test
    @SuppressWarnings("unchecked")
    void asyncApiRoutedOrderOutcomeDeadLetter_operation_isConsumerOwnedSend() throws Exception {
        Map<String, Object> doc = loadCrossOrgAsyncApiYaml();
        String channelKey = deadLetterChannelKey(doc);

        Map<String, Object> operations = (Map<String, Object>) doc.get("operations");
        long sendOps = operations.values().stream()
                .map(o -> (Map<String, Object>) o)
                .filter(o -> "send".equals(o.get("action")))
                .filter(o -> ("#/channels/" + channelKey).equals(
                        ((Map<String, Object>) o.get("channel")).get("$ref")))
                .count();
        assertThat(sendOps)
                .as("exactly one consumer-owned send operation on the dead-letter channel")
                .isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void asyncApiRoutedOrderOutcomeDeadLetter_message_headersListDiagnosticContract() throws Exception {
        Map<String, Object> doc = loadCrossOrgAsyncApiYaml();
        Map<String, Object> channel = deadLetterChannel(doc);

        Map<String, Object> channelMessages = (Map<String, Object>) channel.get("messages");
        assertThat(channelMessages).as("dead-letter channel must declare a message").isNotEmpty();
        Map<String, Object> messageRef = (Map<String, Object>) channelMessages.values().iterator().next();
        String ref = (String) messageRef.get("$ref");
        assertThat(ref).as("dead-letter message must reference components.messages").startsWith("#/components/messages/");
        Map<String, Object> message = (Map<String, Object>)
                ((Map<String, Object>) ((Map<String, Object>) doc.get("components")).get("messages"))
                        .get(ref.substring("#/components/messages/".length()));
        Map<String, Object> headers = (Map<String, Object>) message.get("headers");
        assertThat(headers).as("dead-letter message must declare a headers schema").isNotNull();

        Map<String, Object> properties = (Map<String, Object>) headers.get("properties");
        assertThat(properties.keySet())
                .containsExactlyInAnyOrder(
                        "mmx-dlq-failure-class",
                        "mmx-dlq-failure-reason",
                        "mmx-dlq-source-topic",
                        "mmx-dlq-source-partition",
                        "mmx-dlq-source-offset",
                        "mmx-dlq-attempts",
                        "mmx-dlq-detected-at");

        Map<String, Object> failureClass = (Map<String, Object>) properties.get("mmx-dlq-failure-class");
        assertThat((Iterable<Object>) failureClass.get("enum"))
                .as("mmx-dlq-failure-class enum")
                .containsExactlyInAnyOrder("PAIR_INTEGRITY", "MALFORMED_PAYLOAD");
    }

    @Test
    void openApiCodegen_orderResponses_exposeRejectionOriginGetter() throws Exception {
        for (String name : new String[] {"OrderSummaryResponse", "OrderDetailsResponse"}) {
            Class<?> responseClass = Class.forName("com.mmx.order.adapter.in.rest.generated.model." + name);
            java.lang.reflect.Method getter = responseClass.getMethod("getRejectionOrigin");
            assertThat(getter.getReturnType().getSimpleName())
                    .as("%s generated by OpenAPI codegen must expose getRejectionOrigin()", name)
                    .isEqualTo("RejectionOrigin");
        }
    }

    @Test
    void openApiCodegen_rejectionOrigin_declaresExactContractEnumValues() throws Exception {
        Class<?> rejectionOriginClass = Class.forName(
                "com.mmx.order.adapter.in.rest.generated.model.RejectionOrigin");
        assertThat(rejectionOriginClass.isEnum())
                .as("RejectionOrigin generated by OpenAPI codegen must be an enum")
                .isTrue();

        Set<String> enumConstants = new HashSet<>();
        for (Object constant : rejectionOriginClass.getEnumConstants()) {
            enumConstants.add(((Enum<?>) constant).name());
        }
        assertThat(enumConstants)
                .as("RejectionOrigin enum must declare exactly TRADER and ROUTING_FAILURE per OpenAPI contract")
                .containsExactlyInAnyOrder("TRADER", "ROUTING_FAILURE");
    }

    private static final String DEAD_LETTER_ADDRESS =
            "mmx.routed-order-outcome.{hubOrgCode}.dlq.{consumerOrgCode}";

    @SuppressWarnings("unchecked")
    private String deadLetterChannelKey(Map<String, Object> doc) {
        Map<String, Object> channels = (Map<String, Object>) doc.get("channels");
        return channels.entrySet().stream()
                .filter(e -> DEAD_LETTER_ADDRESS.equals(((Map<String, Object>) e.getValue()).get("address")))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "007 asyncapi.yaml must declare a channel with address " + DEAD_LETTER_ADDRESS));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> deadLetterChannel(Map<String, Object> doc) {
        return (Map<String, Object>) ((Map<String, Object>) doc.get("channels")).get(deadLetterChannelKey(doc));
    }

    private void assertAsyncApiMessagePayloadRef(String messageName, String expectedRef) throws Exception {
        Map<String, Object> asyncApiDoc = loadAsyncApiYaml();

        @SuppressWarnings("unchecked")
        Map<String, Object> messages = (Map<String, Object>)
                ((Map<String, Object>) asyncApiDoc.get("components")).get("messages");
        @SuppressWarnings("unchecked")
        Map<String, Object> message = (Map<String, Object>) messages.get(messageName);
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) message.get("payload");

        assertThat(payload.get("$ref"))
                .as("AsyncAPI %s payload must reference external canonical schema", messageName)
                .isEqualTo(expectedRef);
    }

    private void assertCrossOrgAsyncApiMessagePayloadRef(String messageName, String expectedRef) throws Exception {
        Map<String, Object> asyncApiDoc = loadCrossOrgAsyncApiYaml();

        @SuppressWarnings("unchecked")
        Map<String, Object> messages = (Map<String, Object>)
                ((Map<String, Object>) asyncApiDoc.get("components")).get("messages");
        @SuppressWarnings("unchecked")
        Map<String, Object> message = (Map<String, Object>) messages.get(messageName);
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) message.get("payload");

        assertThat(payload.get("$ref"))
                .as("AsyncAPI %s payload must reference external canonical schema", messageName)
                .isEqualTo(expectedRef);
    }

    private void assertClasspathSchemaMatchesCanonicalFile(String schemaFileName) throws Exception {
        JsonNode classpathSchema = loadClasspathSchema(schemaFileName);
        JsonNode fileSchema = loadCanonicalSchemaFile(schemaFileName);

        Set<String> classpathRequired = new HashSet<>();
        classpathSchema.path("required").forEach(n -> classpathRequired.add(n.asText()));

        Set<String> fileRequired = new HashSet<>();
        fileSchema.path("required").forEach(n -> fileRequired.add(n.asText()));

        assertThat(classpathRequired)
                .as("classpath schema 'required' must match canonical %s on disk", schemaFileName)
                .containsExactlyInAnyOrderElementsOf(fileRequired);
    }

    private void assertClasspathSchemaPropertiesMatchCanonicalFile(String schemaFileName) throws Exception {
        JsonNode classpathSchema = loadClasspathSchema(schemaFileName);
        JsonNode fileSchema = loadCanonicalSchemaFile(schemaFileName);

        Set<String> classpathProperties = new HashSet<>();
        classpathSchema.path("properties").fieldNames().forEachRemaining(classpathProperties::add);

        Set<String> fileProperties = new HashSet<>();
        fileSchema.path("properties").fieldNames().forEachRemaining(fileProperties::add);

        assertThat(classpathProperties)
                .as("classpath schema 'properties' keys must match canonical %s on disk", schemaFileName)
                .containsExactlyInAnyOrderElementsOf(fileProperties);
    }

    private JsonNode loadClasspathSchema(String schemaFileName) throws Exception {
        String classpath = "/contracts/" + schemaFileName;
        try (InputStream in = getClass().getResourceAsStream(classpath)) {
            Objects.requireNonNull(in, "Missing classpath schema " + classpath);
            return JSON.readTree(in);
        }
    }

    private JsonNode loadCanonicalSchemaFile(String schemaFileName) throws Exception {
        Path schemaPath = resolveSchemaPath(schemaFileName);
        return JSON.readTree(Files.readString(schemaPath));
    }

    private Map<String, Object> loadAsyncApiYaml() throws Exception {
        Path contractPath = resolveAsyncApiPath();
        try (InputStream in = Files.newInputStream(contractPath)) {
            return new Yaml().load(in);
        }
    }

    private Path resolveSchemaPath(String schemaFileName) {
        Path candidate =
                Paths.get("../../contracts/002-trader-orders-views/schemas/" + schemaFileName)
                        .toAbsolutePath()
                        .normalize();
        if (Files.exists(candidate)) {
            return candidate;
        }
        Path dir = Paths.get("").toAbsolutePath();
        while (dir != null) {
            Path target = dir.resolve("contracts/002-trader-orders-views/schemas/" + schemaFileName);
            if (Files.exists(target)) {
                return target;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("Cannot locate canonical schema. Searched: " + candidate);
    }

    private Path resolveAsyncApiPath() {
        Path candidate = Paths.get(ASYNCAPI_CONTRACT_RELATIVE).toAbsolutePath().normalize();
        if (Files.exists(candidate)) {
            return candidate;
        }
        Path dir = Paths.get("").toAbsolutePath();
        while (dir != null) {
            Path target = dir.resolve("contracts/002-trader-orders-views/asyncapi.yaml");
            if (Files.exists(target)) {
                return target;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException(
                "Cannot locate contracts/002-trader-orders-views/asyncapi.yaml. "
                        + "Searched relative path: " + candidate);
    }

    private Map<String, Object> loadCrossOrgAsyncApiYaml() throws Exception {
        Path contractPath = resolveCrossOrgAsyncApiPath();
        try (InputStream in = Files.newInputStream(contractPath)) {
            return new Yaml().load(in);
        }
    }

    private Path resolveCrossOrgAsyncApiPath() {
        Path dir = Paths.get("").toAbsolutePath();
        while (dir != null) {
            Path target = dir.resolve("contracts/007-cross-org-routing/asyncapi.yaml");
            if (Files.exists(target)) {
                return target;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("Cannot locate contracts/007-cross-org-routing/asyncapi.yaml");
    }

    private Path resolveCrossOrgSchemaPath(String schemaFileName) {
        Path dir = Paths.get("").toAbsolutePath();
        while (dir != null) {
            Path target = dir.resolve("contracts/007-cross-org-routing/schemas/" + schemaFileName);
            if (Files.exists(target)) {
                return target;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("Cannot locate contracts/007-cross-org-routing/schemas/" + schemaFileName);
    }
}
