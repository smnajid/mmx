package com.mmx.order.config;

import com.mmx.order.MmxApplication;
import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.LegARequestOutbox.Claim;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.UnitOfWork;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import com.mmx.order.support.SharedPostgresTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The stored Leg A requests on PostgreSQL, wired as in a client deployment (spec {@code order-routing}: the
 * order and its request commit together; several instances may resend at once). Relays are off and the
 * {@code rest-test} profile is not active: its seeders assume a hub.
 */
@Tag("integration")
@TestPropertySource(properties = {
        "mmx.organisation.code=CGEG",
        "mmx.cross-org.role=client",
        "mmx.cross-org.own-legal-entity-codes=CGD",
        "mmx.cross-org.remote-routing-gateway.base-url=http://localhost:1",
        "mmx.cross-org.remote-routing-gateway.credential-key=unused",
        "mmx.cross-org.external-identity.base-url=http://localhost:1",
        "mmx.cross-org.circuit.failure-threshold=5",
        "mmx.cross-org.circuit.recovery-duration-ms=30000",
        "mmx.cross-org.consumer-enabled=false",
        "mmx.backoffice.outbox.relay-enabled=false",
        "mmx.oncall.outbox.relay-enabled=false",
        "mmx.institution.outbox.relay-enabled=false",
        "mmx.leg-a.outbox.relay-enabled=false",
})
@SpringBootTest(classes = MmxApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LegARequestOutboxIntegrationTest extends SharedPostgresTestBase {

    @Autowired
    LegARequestOutbox outbox;

    @Autowired
    UnitOfWork unitOfWork;

    @Autowired
    OrderRepository orderRepository;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @BeforeEach
    void emptyOutbox() {
        jdbcTemplate.update("DELETE FROM leg_a_request_outbox");
    }

    @Test
    void schedule_withoutATransaction_fails() {
        MoneyMarketOrder order = unitOfWork.execute(() -> orderRepository.saveNewClientOrder(newOrder()));

        assertThatThrownBy(() -> outbox.schedule(order.getId(), requestFor(order), Instant.now()))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(storedRequests()).isZero();
    }

    @Test
    void anOrderAndItsRequest_rollBackTogether() {
        MoneyMarketOrder order = newOrder();

        assertThatThrownBy(() -> unitOfWork.run(() -> {
            MoneyMarketOrder saved = orderRepository.saveNewClientOrder(order);
            outbox.schedule(saved.getId(), requestFor(saved), Instant.now());
            throw new IllegalStateException("fails after both writes");
        })).hasMessage("fails after both writes");

        assertThat(storedOrders(order)).isZero();
        assertThat(storedRequests()).isZero();
    }

    @Test
    void aNestedUnitOfWork_joinsTheRunningOne() {
        MoneyMarketOrder order = newOrder();

        assertThatThrownBy(() -> unitOfWork.run(() -> {
            unitOfWork.run(() -> orderRepository.saveNewClientOrder(order));
            throw new IllegalStateException("the outer unit fails after the inner one returned");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(storedOrders(order)).isZero();
    }

    @Test
    void concurrentClaims_neverReturnTheSameRequest_andNeverWaitForEachOther() throws Exception {
        MoneyMarketOrder first = storeOrderWithRequest();
        MoneyMarketOrder second = storeOrderWithRequest();
        Instant due = Instant.now().plus(Duration.ofDays(1));
        CountDownLatch firstClaimed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService instances = Executors.newFixedThreadPool(2);
        try {
            // One instance holds its claim open: not yet committed.
            Future<Optional<Claim>> held = instances.submit(() -> unitOfWork.execute(() -> {
                Optional<Claim> claimed = outbox.claimNextDue(due);
                firstClaimed.countDown();
                awaitQuietly(release);
                return claimed;
            }));
            assertThat(firstClaimed.await(10, TimeUnit.SECONDS)).isTrue();

            Optional<Claim> other = claimWithoutWaiting(instances, due);
            Optional<Claim> none = claimWithoutWaiting(instances, due);
            release.countDown();
            Optional<Claim> claimed = held.get(10, TimeUnit.SECONDS);

            assertThat(claimed).isPresent();
            assertThat(other).isPresent();
            assertThat(List.of(claimed.get().clientOrderId(), other.get().clientOrderId()))
                    .containsExactlyInAnyOrder(first.getId(), second.getId());
            assertThat(none).as("both requests are claimed").isEmpty();
        } finally {
            release.countDown();
            instances.shutdownNow();
        }
    }

    @Test
    void aClaimedRequest_isTheStoredOne() {
        MoneyMarketOrder order = storeOrderWithRequest();

        Optional<Claim> claimed =
                unitOfWork.execute(() -> outbox.claimNextDue(Instant.now().plus(Duration.ofDays(1))));

        assertThat(claimed).hasValueSatisfying(claim -> {
            assertThat(claim.clientOrderId()).isEqualTo(order.getId());
            assertThat(claim.request()).isEqualTo(requestFor(order));
            assertThat(claim.attempt()).isEqualTo(2);
        });
    }

    @Test
    void aClosedRequest_isNeverClaimed() {
        MoneyMarketOrder order = storeOrderWithRequest();

        unitOfWork.run(() -> outbox.close(requestFor(order).routingId()));
        Optional<Claim> claimed =
                unitOfWork.execute(() -> outbox.claimNextDue(Instant.now().plus(Duration.ofDays(365))));

        assertThat(claimed).isEmpty();
    }

    @Test
    void aReleasedClaim_keepsItsTurnAsTheLongestDue_andItsAttemptCount() {
        MoneyMarketOrder first = storeOrderWithRequest();
        MoneyMarketOrder second = storeOrderWithRequest();
        Instant due = Instant.now().plus(Duration.ofDays(1));
        Claim claimed = unitOfWork.execute(() -> outbox.claimNextDue(due)).orElseThrow();
        assertThat(claimed.clientOrderId()).isEqualTo(first.getId());

        unitOfWork.run(() -> outbox.release(claimed));

        assertThat(unitOfWork.execute(() -> outbox.claimNextDue(due))).contains(claimed);
        assertThat(unitOfWork.execute(() -> outbox.claimNextDue(due)))
                .map(Claim::clientOrderId)
                .contains(second.getId());
    }

    @Test
    void releasingAClaimThatWasClaimedAgain_changesNothing() {
        storeOrderWithRequest();
        Instant due = Instant.now().plus(Duration.ofDays(1));
        Claim stale = unitOfWork.execute(() -> outbox.claimNextDue(due)).orElseThrow();
        Claim latest = unitOfWork.execute(() -> outbox.claimNextDue(due.plus(Duration.ofDays(1)))).orElseThrow();

        unitOfWork.run(() -> outbox.release(stale));

        assertThat(unitOfWork.execute(() -> outbox.claimNextDue(due))).isEmpty();
        assertThat(latest.attempt()).isEqualTo(stale.attempt() + 1);
    }

    @Test
    void release_withoutATransaction_fails() {
        storeOrderWithRequest();
        Claim claimed = unitOfWork.execute(() -> outbox.claimNextDue(Instant.now().plus(Duration.ofDays(1))))
                .orElseThrow();

        assertThatThrownBy(() -> outbox.release(claimed)).isInstanceOf(IllegalTransactionStateException.class);
    }

    /** A claim by another instance, which must not wait for the claim that is still open. */
    private Optional<Claim> claimWithoutWaiting(ExecutorService instances, Instant due) throws Exception {
        Future<Optional<Claim>> claim =
                instances.submit(() -> unitOfWork.execute(() -> outbox.claimNextDue(due)));
        assertThat(claim).as("a claim while another is open").succeedsWithin(Duration.ofSeconds(5));
        return claim.get();
    }

    private MoneyMarketOrder storeOrderWithRequest() {
        return unitOfWork.execute(() -> {
            MoneyMarketOrder saved = orderRepository.saveNewClientOrder(newOrder());
            outbox.schedule(saved.getId(), requestFor(saved), Instant.now());
            return saved;
        });
    }

    private int storedRequests() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM leg_a_request_outbox", Integer.class);
    }

    private int storedOrders(MoneyMarketOrder order) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM money_market_order WHERE id = ?", Integer.class, order.getId());
    }

    private static MoneyMarketOrder newOrder() {
        return MoneyMarketOrder.create(
                new ExternalOrderReference("CGD-OUTBOX-" + UUID.randomUUID()),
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
                "Outbox Bank",
                LocalDate.now());
    }

    private static RemoteRoutingRequest requestFor(MoneyMarketOrder order) {
        return new RemoteRoutingRequest(
                order.getLegalEntityCode(),
                RoutingId.fromClientOrderId(order.getId()),
                new PortfolioNumber("LOC-EUR-001"),
                "SGX-01",
                order.getExternalOrderReference(),
                "EUR",
                new BigDecimal("1000000.00"),
                LocalDate.of(2027, 1, 15),
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                Tenor._3M,
                null,
                null,
                null,
                "CGD-SGX-T");
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
