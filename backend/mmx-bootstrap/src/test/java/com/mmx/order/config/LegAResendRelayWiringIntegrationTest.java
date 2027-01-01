package com.mmx.order.config;

import com.mmx.order.MmxApplication;
import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.UnitOfWork;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import com.mmx.order.support.SharedPostgresTestBase;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * A client deployment with its leg-A relay on, as deployed: a request that was committed and never sent is
 * resent by the scheduled relay alone (spec {@code order-routing}: a crash after the commit is recovered).
 *
 * <p>It runs on its own database, not the shared schema: a polling relay would race the other classes'
 * Flyway clean+migrate.
 */
@Tag("integration")
class LegAResendRelayWiringIntegrationTest {

    @Test
    void aStoredRequestThatWasNeverSent_isResentByTheScheduledRelay() throws Exception {
        PostgreSQLContainer<?> pg = SharedPostgresTestBase.postgres();
        String database = "leg_a_relay_" + System.nanoTime();
        try (Connection connection = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        HttpServer hub = startAcceptingHub();
        try (ConfigurableApplicationContext client = boot(pg, database, hub.getAddress().getPort())) {
            UnitOfWork unitOfWork = client.getBean(UnitOfWork.class);
            OrderRepository orders = client.getBean(OrderRepository.class);
            LegARequestOutbox outbox = client.getBean(LegARequestOutbox.class);

            MoneyMarketOrder order = unitOfWork.execute(() -> {
                MoneyMarketOrder saved = orders.saveNewClientOrder(newOrder());
                outbox.schedule(saved.getId(), requestFor(saved), Instant.now());
                return saved;
            });

            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(
                            orders.findById(order.getId()).orElseThrow().getStatus())
                    .isEqualTo(OrderStatus.ROUTED));
        } finally {
            hub.stop(0);
        }
    }

    private static ConfigurableApplicationContext boot(PostgreSQLContainer<?> pg, String database, int hubPort) {
        String[] properties = {
                "--server.port=0",
                "--spring.jmx.enabled=false",
                "--spring.datasource.url=jdbc:postgresql://" + pg.getHost() + ":"
                        + pg.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/" + database,
                "--spring.datasource.username=" + pg.getUsername(),
                "--spring.datasource.password=" + pg.getPassword(),
                "--mmx.organisation.code=CGEG",
                "--mmx.cross-org.role=client",
                "--mmx.cross-org.own-legal-entity-codes=CGD",
                "--mmx.cross-org.remote-routing-gateway.base-url=http://localhost:" + hubPort,
                "--mmx.cross-org.remote-routing-gateway.credential-key=test-client-key",
                "--mmx.cross-org.external-identity.base-url=http://localhost:1",
                "--mmx.cross-org.circuit.failure-threshold=5",
                "--mmx.cross-org.circuit.recovery-duration-ms=30000",
                "--mmx.cross-org.consumer-enabled=false",
                "--mmx.leg-a.outbox.initial-backoff-ms=200",
                "--mmx.leg-a.outbox.poll-interval-ms=100",
                "--mmx.backoffice.outbox.relay-enabled=false",
                "--mmx.oncall.outbox.relay-enabled=false",
                "--mmx.institution.outbox.relay-enabled=false",
        };
        return new SpringApplicationBuilder(MmxApplication.class).run(properties);
    }

    private static HttpServer startAcceptingHub() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/v1/cross-org/routed-orders", exchange -> {
            byte[] body = "{\"outcome\":\"ACCEPTED\",\"acceptedAt\":\"%s\"}".formatted(Instant.now())
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    private static MoneyMarketOrder newOrder() {
        return MoneyMarketOrder.create(
                new ExternalOrderReference("CGD-RELAY-1"),
                new LegalEntityCode("CGD"),
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                new PortfolioNumber("CGD-PM-1"),
                "EUR",
                new BigDecimal("1000000.00"),
                LocalDate.now().plusDays(10),
                null,
                Tenor._3M,
                null,
                null,
                "CGD-I01",
                "Relay Bank",
                LocalDate.now());
    }

    private static RemoteRoutingRequest requestFor(MoneyMarketOrder order) {
        return new RemoteRoutingRequest(
                order.getLegalEntityCode(),
                RoutingId.fromClientOrderId(order.getId()),
                new PortfolioNumber("LOC-EUR-001"),
                "SGX-01",
                order.getExternalOrderReference(),
                order.getCurrency(),
                order.getAmount(),
                order.getValueDate(),
                order.getOrderType(),
                order.getOrderOperation(),
                order.getTenor(),
                null,
                null,
                null,
                "CGD-SGX-T");
    }
}
