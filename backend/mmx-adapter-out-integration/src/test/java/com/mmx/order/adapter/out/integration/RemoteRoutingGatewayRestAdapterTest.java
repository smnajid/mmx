package com.mmx.order.adapter.out.integration;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mmx.order.application.port.out.RemoteRoutingInvalidRequestException;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RemoteRoutingTransientFailureException;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CGEG REST client for leg-A: calls LODH {@code POST /api/v1/cross-org/routed-orders} with the
 * resolved hub-side portfolio + hub-native institution code, the {@code X-MMX-CrossOrg-Key} transport
 * credential, and returns the accept/reject response.
 *
 * <p>Spec: {@code order-routing} — cross-org routing transport backbone.
 */
@Tag("fast")
class RemoteRoutingGatewayRestAdapterTest {

    private static final String CREDENTIAL = "key-cgd";
    private static final LegalEntityCode CLIENT_LE = new LegalEntityCode("CGD");
    private static final Duration SHORT_LIMIT = Duration.ofMillis(500);

    private HttpServer server;
    private int port;
    private CapturingHandler handler;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        port = server.getAddress().getPort();
        handler = new CapturingHandler();
        server.createContext("/", handler);
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void route_on200_returnsAccept_andSendsCredentialHeaderAndBody() throws Exception {
        handler.respondWith(200, """
                {"outcome":"ACCEPTED","originatingLegalEntityCode":"CGD","routingId":"%s","acceptedAt":"2026-08-02T12:00:00Z"}
                """.formatted(routingUuid()));

        var adapter = new RemoteRoutingGatewayRestAdapter("http://localhost:" + port, CREDENTIAL);

        RemoteRoutingResponse response = adapter.route(termRequest());

        assertThat(response.isAccepted()).isTrue();
        assertThat(((RemoteRoutingResponse.Accept) response).acceptedAt().toString())
                .isEqualTo("2026-08-02T12:00:00Z");

        assertThat(handler.capturedCredentialHeader).isEqualTo(CREDENTIAL);
        JsonNode body = handler.capturedBody();
        assertThat(body.get("portfolioNumber").asText()).isEqualTo("LOC-EUR-001");
        assertThat(body.get("institutionCode").asText()).isEqualTo("HSBC-01");
        assertThat(body.get("currency").asText()).isEqualTo("EUR");
        assertThat(body.get("amount").asDouble()).isEqualTo(1000000.00);
        assertThat(body.get("orderType").asText()).isEqualTo("TERM");
        assertThat(body.get("orderOperation").asText()).isEqualTo("SUBSCRIPTION");
        assertThat(body.get("tenor").asText()).isEqualTo("3M");
        assertThat(body.get("clientCounterpartyAccount").asText()).isEqualTo("CGD-CLIENT-ACC");
    }

    @Test
    void route_on422_returnsReject() {
        handler.respondWith(422, """
                {"outcome":"REJECTED","originatingLegalEntityCode":"CGD","routingId":"%s","reason":"Grant validation failed"}
                """.formatted(routingUuid()));

        var adapter = new RemoteRoutingGatewayRestAdapter("http://localhost:" + port, CREDENTIAL);

        RemoteRoutingResponse response = adapter.route(termRequest());

        assertThat(response.isRejected()).isTrue();
        assertThat(((RemoteRoutingResponse.Reject) response).reason()).isEqualTo("Grant validation failed");
    }

    @Test
    void route_onConnectionRefused_throwsTransientFailure_andLogsItsKind() {
        var adapter = new RemoteRoutingGatewayRestAdapter("http://localhost:1", CREDENTIAL);

        List<ILoggingEvent> logged = loggedWhile(() -> assertThatThrownBy(() -> adapter.route(termRequest()))
                .isInstanceOf(RemoteRoutingTransientFailureException.class));

        assertNoAnswerWarning(logged, "ConnectException");
    }

    @Test
    void route_on400_throwsInvalidRequest_whichConcernsThisRequestOnly() {
        handler.respondWith(400, "Bad Request");

        var adapter = new RemoteRoutingGatewayRestAdapter("http://localhost:" + port, CREDENTIAL);

        assertThatThrownBy(() -> adapter.route(termRequest()))
                .isExactlyInstanceOf(RemoteRoutingInvalidRequestException.class)
                .hasMessageContaining("400");
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 500})
    void route_onOtherUnansweredStatus_throwsThePlainTransientFailure(int status) {
        handler.respondWith(status, "no answer");

        var adapter = new RemoteRoutingGatewayRestAdapter("http://localhost:" + port, CREDENTIAL);

        assertThatThrownBy(() -> adapter.route(termRequest()))
                .isExactlyInstanceOf(RemoteRoutingTransientFailureException.class)
                .hasMessageContaining(String.valueOf(status));
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403})
    void route_onRefusedStatus_logsAWarningWithoutTheResponseBody(int status) {
        handler.respondWith(status, "echo of CGD-CLIENT-ACC");
        var adapter = new RemoteRoutingGatewayRestAdapter("http://localhost:" + port, CREDENTIAL);

        List<ILoggingEvent> logged = loggedWhile(() -> assertThatThrownBy(() -> adapter.route(termRequest()))
                .isInstanceOf(RemoteRoutingTransientFailureException.class));

        assertNoAnswerWarning(logged, String.valueOf(status));
    }

    /** A hub that takes the connection and never answers. */
    @Test
    void route_onTimeout_throwsThePlainTransientFailure_andLogsItsKind() throws Exception {
        try (var silentHub = new ServerSocket(0)) {
            var adapter = new RemoteRoutingGatewayRestAdapter(
                    "http://localhost:" + silentHub.getLocalPort(), CREDENTIAL, SHORT_LIMIT);

            List<ILoggingEvent> logged = loggedWhile(() -> assertThatThrownBy(() -> adapter.route(termRequest()))
                    .isExactlyInstanceOf(RemoteRoutingTransientFailureException.class)
                    .hasCauseInstanceOf(TimeoutException.class));

            assertNoAnswerWarning(logged, "TimeoutException");
        }
    }

    @Test
    void route_whenTheBodyStalls_endsAsATransientFailureWithinTheLimit_andCancelsTheExchange() throws Exception {
        try (var hub = new StallingHub()) {
            var adapter = new RemoteRoutingGatewayRestAdapter(hub.baseUrl(), CREDENTIAL, SHORT_LIMIT);

            CompletableFuture<RemoteRoutingResponse> call =
                    CompletableFuture.supplyAsync(() -> adapter.route(termRequest()));

            assertThat(call)
                    .failsWithin(Duration.ofSeconds(5))
                    .withThrowableOfType(ExecutionException.class)
                    .withCauseExactlyInstanceOf(RemoteRoutingTransientFailureException.class);
            assertThat(hub.connectionClosedByClient()).as("the exchange was cancelled").isTrue();
        }
    }

    @Test
    void route_onAnInterruptedThread_keepsTheInterruptFlag_andCancelsTheExchange() throws Exception {
        try (var hub = new StallingHub()) {
            var adapter = new RemoteRoutingGatewayRestAdapter(hub.baseUrl(), CREDENTIAL, Duration.ofSeconds(30));
            var failure = new AtomicReference<RuntimeException>();
            var interrupted = new AtomicBoolean();
            Thread caller = new Thread(() -> {
                try {
                    adapter.route(termRequest());
                } catch (RuntimeException ex) {
                    failure.set(ex);
                    interrupted.set(Thread.currentThread().isInterrupted());
                }
            });
            caller.start();
            hub.awaitRequest();

            caller.interrupt();
            caller.join(5_000);

            assertThat(failure.get()).isExactlyInstanceOf(RemoteRoutingTransientFailureException.class);
            assertThat(interrupted).as("interrupt flag").isTrue();
            assertThat(hub.connectionClosedByClient()).as("the exchange was cancelled").isTrue();
        }
    }

    private static List<ILoggingEvent> loggedWhile(Runnable action) {
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        var logger = (Logger) LoggerFactory.getLogger(RemoteRoutingGatewayRestAdapter.class);
        logger.addAppender(logs);
        try {
            action.run();
        } finally {
            logger.detachAppender(logs);
        }
        return logs.list;
    }

    /** One warning naming the request and what went wrong, with nothing of the request or response in it. */
    private static void assertNoAnswerWarning(List<ILoggingEvent> logged, String kind) {
        assertThat(logged).singleElement().satisfies(event -> {
            assertThat(event.getLevel()).isEqualTo(Level.WARN);
            assertThat(event.getFormattedMessage())
                    .contains(routingUuid().toString(), kind)
                    .doesNotContain("CGD-CLIENT-ACC", CREDENTIAL);
            assertThat(event.getThrowableProxy()).as("an exception message can quote the request").isNull();
        });
    }

    private static UUID routingUuid() {
        return UUID.fromString("11111111-1111-1111-1111-111111111111");
    }

    private static RemoteRoutingRequest termRequest() {
        return new RemoteRoutingRequest(
                CLIENT_LE,
                new RoutingId(routingUuid()),
                new PortfolioNumber("LOC-EUR-001"),
                "HSBC-01",
                new ExternalOrderReference("CGD-PM-1"),
                "EUR",
                new BigDecimal("1000000.00"),
                LocalDate.of(2026, 8, 7),
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                Tenor._3M,
                null,
                new BigDecimal("3.25"),
                null,
                "CGD-CLIENT-ACC");
    }

    /** A hub that sends the response headers and the start of the body, then nothing more. */
    private static final class StallingHub implements AutoCloseable {

        private final ServerSocket server;
        private final CountDownLatch requestReceived = new CountDownLatch(1);
        private final CountDownLatch closedByClient = new CountDownLatch(1);
        private volatile Socket connection;

        StallingHub() throws IOException {
            server = new ServerSocket(0);
            Thread serving = new Thread(this::serve);
            serving.setDaemon(true);
            serving.start();
        }

        String baseUrl() {
            return "http://localhost:" + server.getLocalPort();
        }

        void awaitRequest() throws InterruptedException {
            assertThat(requestReceived.await(5, TimeUnit.SECONDS)).as("request reached the hub").isTrue();
        }

        boolean connectionClosedByClient() throws InterruptedException {
            return closedByClient.await(5, TimeUnit.SECONDS);
        }

        private void serve() {
            try {
                connection = server.accept();
                InputStream in = connection.getInputStream();
                byte[] buffer = new byte[8192];
                if (in.read(buffer) < 0) {
                    return;
                }
                connection.getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 1000\r\n\r\n{"
                                .getBytes(StandardCharsets.US_ASCII));
                connection.getOutputStream().flush();
                requestReceived.countDown();
                while (in.read(buffer) >= 0) {
                    // the rest of the request; the stream ends when the client closes
                }
                closedByClient.countDown();
            } catch (SocketException reset) {
                if (!server.isClosed()) {
                    closedByClient.countDown();
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
            if (connection != null) {
                connection.close();
            }
        }
    }

    private static class CapturingHandler implements com.sun.net.httpserver.HttpHandler {

        private int status;
        private String body;
        private String capturedCredentialHeader;
        private byte[] capturedRawBody;

        void respondWith(int status, String body) {
            this.status = status;
            this.body = body;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            capturedCredentialHeader = exchange.getRequestHeaders().getFirst("X-MMX-CrossOrg-Key");
            capturedRawBody = exchange.getRequestBody().readAllBytes();
            byte[] resp = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        }

        JsonNode capturedBody() throws Exception {
            return new ObjectMapper().readTree(capturedRawBody);
        }
    }
}
