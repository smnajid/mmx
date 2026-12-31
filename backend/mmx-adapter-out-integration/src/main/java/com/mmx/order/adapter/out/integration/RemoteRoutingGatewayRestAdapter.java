package com.mmx.order.adapter.out.integration;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mmx.order.application.port.out.RemoteRoutingGateway;
import com.mmx.order.application.port.out.RemoteRoutingInvalidRequestException;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RemoteRoutingTransientFailureException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * CGEG leg-A REST client. Posts a {@link RemoteRoutingRequest} to the LODH inbound
 * {@code POST /api/v1/cross-org/routed-orders} endpoint with the {@code X-MMX-CrossOrg-Key} transport
 * credential. On 200 returns accept; on 422 returns reject. Anything else is no answer, so the stored
 * request is resent: 400 throws {@link RemoteRoutingInvalidRequestException}, which concerns this request
 * only and does not count toward the caller's circuit breaker; any other status or a transport error throws
 * {@link RemoteRoutingTransientFailureException}, which does. One call sends one request.
 *
 * <p>The whole exchange, response body included, ends within the time limit; an exchange still running then, or
 * whose caller is interrupted, is cancelled. {@link HttpRequest.Builder#timeout} would not do: it stops counting
 * once the response headers arrive.
 *
 * <p>Spec: {@code order-routing} — cross-org routing transport backbone.
 */
public final class RemoteRoutingGatewayRestAdapter implements RemoteRoutingGateway {

    private static final Logger log = LoggerFactory.getLogger(RemoteRoutingGatewayRestAdapter.class);
    private static final String CREDENTIAL_HEADER = "X-MMX-CrossOrg-Key";
    private static final ObjectMapper JSON = new ObjectMapper().setSerializationInclusion(
            JsonInclude.Include.NON_NULL);

    private final String baseUrl;
    private final String credentialKey;
    private final HttpClient httpClient;
    private final Duration timeLimit;

    public RemoteRoutingGatewayRestAdapter(String baseUrl, String credentialKey) {
        this(baseUrl, credentialKey, Duration.ofSeconds(10));
    }

    /** @param timeLimit how long one exchange may take; shortened by tests */
    RemoteRoutingGatewayRestAdapter(String baseUrl, String credentialKey, Duration timeLimit) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.credentialKey = credentialKey;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.timeLimit = timeLimit;
    }

    @Override
    public RemoteRoutingResponse route(RemoteRoutingRequest request) {
        try {
            String json = JSON.writeValueAsString(toRequestBody(request));
            HttpRequest httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + "/api/v1/cross-org/routed-orders"))
                    .header("Content-Type", "application/json")
                    .header(CREDENTIAL_HEADER, credentialKey)
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();

            HttpResponse<String> response = exchange(httpRequest);
            int status = response.statusCode();

            if (status == 200) {
                return parseAccept(response.body());
            }
            if (status == 422) {
                return new RemoteRoutingResponse.Reject(extractReason(response.body()));
            }
            // The response body is not logged: it can echo the request.
            log.warn("Leg-A request got no answer, routingId={} httpStatus={}", request.routingId(), status);
            if (status == 400) {
                throw new RemoteRoutingInvalidRequestException(
                        "LODH leg-A returned HTTP 400: " + response.body());
            }
            throw new RemoteRoutingTransientFailureException(
                    "LODH leg-A returned HTTP " + status + ": " + response.body());
        } catch (RemoteRoutingTransientFailureException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw noAnswer(request, ex);
        } catch (ExecutionException ex) {
            throw noAnswer(request, ex.getCause());
        } catch (Exception ex) {
            throw noAnswer(request, ex);
        }
    }

    private HttpResponse<String> exchange(HttpRequest request)
            throws InterruptedException, ExecutionException, TimeoutException {
        CompletableFuture<HttpResponse<String>> exchange =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return exchange.get(timeLimit.toNanos(), TimeUnit.NANOSECONDS);
        } finally {
            // Cancels the exchange if it is still running; a completed one is unaffected.
            exchange.cancel(true);
        }
    }

    private static RemoteRoutingTransientFailureException noAnswer(
            RemoteRoutingRequest request, Throwable failure) {
        // Only the class name is logged: a message can quote the request or the response.
        log.warn(
                "Leg-A request got no answer, routingId={} failure={}",
                request.routingId(),
                failure.getClass().getSimpleName());
        return new RemoteRoutingTransientFailureException(
                "LODH leg-A transport failure: " + failure.getMessage(), failure);
    }

    private static LegARequestBody toRequestBody(RemoteRoutingRequest req) {
        return new LegARequestBody(
                req.routingId().value().toString(),
                req.portfolioNumber().value(),
                req.institutionCode(),
                req.originatingExternalOrderReference().value(),
                req.currency(),
                req.amount().doubleValue(),
                req.valueDate().toString(),
                req.orderType().name(),
                req.orderOperation().name(),
                req.tenor() != null ? req.tenor().getCode() : null,
                req.noticePeriod() != null ? req.noticePeriod().getCode() : null,
                req.minimumRate() != null ? req.minimumRate().doubleValue() : null,
                req.sourceContractNumber() != null ? req.sourceContractNumber().value() : null,
                req.clientCounterpartyAccount());
    }

    private static RemoteRoutingResponse.Accept parseAccept(String body) throws Exception {
        JsonNode root = JSON.readTree(body);
        String acceptedAt = root.path("acceptedAt").asText();
        return new RemoteRoutingResponse.Accept(Instant.parse(acceptedAt));
    }

    private static String extractReason(String body) {
        try {
            JsonNode root = JSON.readTree(body);
            return root.path("reason").asText("Routing rejected by hub");
        } catch (Exception ex) {
            return "Routing rejected by hub";
        }
    }

    private record LegARequestBody(
            String routingId,
            String portfolioNumber,
            String institutionCode,
            String originatingExternalOrderReference,
            String currency,
            double amount,
            String valueDate,
            String orderType,
            String orderOperation,
            String tenor,
            String noticePeriod,
            Double minimumRate,
            String sourceContractNumber,
            String clientCounterpartyAccount) {}
}
