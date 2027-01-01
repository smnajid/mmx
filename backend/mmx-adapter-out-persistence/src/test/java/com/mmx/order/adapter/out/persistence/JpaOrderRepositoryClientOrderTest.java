package com.mmx.order.adapter.out.persistence;

import com.mmx.order.adapter.out.persistence.mapper.OrderPersistenceMapper;
import com.mmx.order.adapter.out.persistence.repository.SpringDataOrderRepository;
import com.mmx.order.domain.exception.DuplicateClientOrderException;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutedHubOrderDraft;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The two persistence guarantees remote intake relies on: a concurrent duplicate submission is reported as
 * such, and a Leg A answer can be applied to a client-side order under a row lock.
 *
 * <p>Spec: {@code money-market-order-lifecycle} — intake idempotency by external reference; {@code
 * order-routing} — a status set by leg B takes precedence over leg A.
 */
@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
class JpaOrderRepositoryClientOrderTest {

    private static final LegalEntityCode PAR = new LegalEntityCode("PAR");
    private static final LocalDate TODAY = LocalDate.of(2026, 5, 1);
    /** Long enough to show that a thread is blocked, well under the database lock timeout. */
    private static final long STILL_BLOCKED_AFTER_MS = 500;

    @Autowired SpringDataOrderRepository springDataRepository;
    @Autowired OrderPersistenceMapper mapper;
    @Autowired PlatformTransactionManager transactionManager;

    private JpaOrderRepository repository;
    private TransactionTemplate transaction;
    private ExecutorService otherTransaction;

    @BeforeEach
    void setUp() {
        repository = new JpaOrderRepository(springDataRepository, mapper);
        transaction = new TransactionTemplate(transactionManager);
        otherTransaction = Executors.newSingleThreadExecutor();
        springDataRepository.deleteAll();
    }

    @AfterEach
    void tearDown() {
        otherTransaction.shutdownNow();
        springDataRepository.deleteAll();
    }

    @Test
    void saveNewClientOrder_persistsTheReceivedOrderWithItsRoutingId() {
        MoneyMarketOrder order = clientOrder("PM-NEW-1", PAR);
        order.assignRoutingId(RoutingId.fromClientOrderId(order.getId()));

        repository.saveNewClientOrder(order);

        assertThat(repository.findById(order.getId())).hasValueSatisfying(found -> {
            assertThat(found.getStatus()).isEqualTo(OrderStatus.RECEIVED);
            assertThat(found.getRoutingId()).isEqualTo(RoutingId.fromClientOrderId(order.getId()));
        });
    }

    @Test
    void saveNewClientOrder_sameEntityAndExternalReference_isReportedAsADuplicateClientOrder() {
        repository.saveNewClientOrder(clientOrder("PM-DUP-1", PAR));

        assertThatThrownBy(() -> repository.saveNewClientOrder(clientOrder("PM-DUP-1", PAR)))
                .isInstanceOf(DuplicateClientOrderException.class)
                .hasCauseInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void saveNewClientOrder_otherConstraintViolation_isNotTranslated() {
        MoneyMarketOrder unknownEntity = clientOrder("PM-FK-1", new LegalEntityCode("ZZZ"));

        assertThatThrownBy(() -> repository.saveNewClientOrder(unknownEntity))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void findByIdForUpdate_makesAConcurrentWriterWaitUntilTheReadingTransactionEnds() throws Exception {
        MoneyMarketOrder order = repository.saveNewClientOrder(clientOrder("PM-LOCK-1", PAR));
        CountDownLatch writerStarted = new CountDownLatch(1);

        Future<?> writer = transaction.execute(status -> {
            repository.findByIdForUpdate(order.getId()).orElseThrow();
            Future<?> concurrent = otherTransaction.submit(() -> transaction.executeWithoutResult(inner -> {
                MoneyMarketOrder mine = repository.findById(order.getId()).orElseThrow();
                mine.propagateCancelFromHub(Instant.now());
                writerStarted.countDown();
                repository.save(mine);
            }));
            await(writerStarted);
            assertThatThrownBy(() -> concurrent.get(STILL_BLOCKED_AFTER_MS, TimeUnit.MILLISECONDS))
                    .isInstanceOf(TimeoutException.class);
            return concurrent;
        });

        writer.get(5, TimeUnit.SECONDS);
        assertThat(repository.findById(order.getId()).orElseThrow().getStatus()).isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    void findByIdForUpdate_waitsForAConcurrentWriter_andReturnsTheStatusCommittedLast() throws Exception {
        MoneyMarketOrder order = repository.saveNewClientOrder(clientOrder("PM-LOCK-2", PAR));
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        Future<?> writer = otherTransaction.submit(() -> transaction.executeWithoutResult(status -> {
            MoneyMarketOrder mine = repository.findByIdForUpdate(order.getId()).orElseThrow();
            mine.propagateCancelFromHub(Instant.now());
            repository.save(mine);
            springDataRepository.flush();
            written.countDown();
            await(commit);
        }));
        await(written);

        ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            Future<OrderStatus> read = reader.submit(() -> transaction.execute(
                    status -> repository.findByIdForUpdate(order.getId()).orElseThrow().getStatus()));
            assertThatThrownBy(() -> read.get(STILL_BLOCKED_AFTER_MS, TimeUnit.MILLISECONDS))
                    .isInstanceOf(TimeoutException.class);
            commit.countDown();

            assertThat(read.get(5, TimeUnit.SECONDS)).isEqualTo(OrderStatus.CANCELLED);
            writer.get(5, TimeUnit.SECONDS);
        } finally {
            commit.countDown();
            reader.shutdownNow();
        }
    }

    @Test
    void findRoutedClientOrderByRoutingIdForUpdate_waitsForAConcurrentWriter_andReturnsTheStatusCommittedLast()
            throws Exception {
        MoneyMarketOrder order = clientOrder("PM-LOCK-3", PAR);
        RoutingId routingId = RoutingId.fromClientOrderId(order.getId());
        order.assignRoutingId(routingId);
        repository.saveNewClientOrder(order);
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        Future<?> writer = otherTransaction.submit(() -> transaction.executeWithoutResult(status -> {
            MoneyMarketOrder mine = repository.findByIdForUpdate(order.getId()).orElseThrow();
            mine.propagateCancelFromHub(Instant.now());
            repository.save(mine);
            springDataRepository.flush();
            written.countDown();
            await(commit);
        }));
        await(written);

        ExecutorService reader = Executors.newSingleThreadExecutor();
        try {
            Future<OrderStatus> read = reader.submit(() -> transaction.execute(status ->
                    repository.findRoutedClientOrderByRoutingIdForUpdate(routingId).orElseThrow().getStatus()));
            assertThatThrownBy(() -> read.get(STILL_BLOCKED_AFTER_MS, TimeUnit.MILLISECONDS))
                    .isInstanceOf(TimeoutException.class);
            commit.countDown();

            assertThat(read.get(5, TimeUnit.SECONDS)).isEqualTo(OrderStatus.CANCELLED);
            writer.get(5, TimeUnit.SECONDS);
        } finally {
            commit.countDown();
            reader.shutdownNow();
        }
    }

    @Test
    void findRoutedClientOrderByRoutingIdForUpdate_doesNotReturnTheHubSideOrderOfThatRoutingId() {
        RoutingId routingId = RoutingId.fromClientOrderId(UUID.randomUUID());
        repository.save(MoneyMarketOrder.createHubSideFromRouting(
                new RoutedHubOrderDraft(
                        new LegalEntityCode("LOC"),
                        new PortfolioNumber("PF-001"),
                        "BNPPAR",
                        "BNP",
                        "EUR",
                        new BigDecimal("1000000.00"),
                        TODAY.plusDays(2),
                        OrderType.TERM,
                        OrderOperation.SUBSCRIPTION,
                        Tenor._3M,
                        null,
                        new BigDecimal("3.25"),
                        null,
                        routingId,
                        PAR,
                        new ExternalOrderReference("PM-HUB-1")),
                TODAY));

        assertThat(lockedClientRead(routingId)).isEmpty();
    }

    @Test
    void findRoutedClientOrderByRoutingIdForUpdate_isEmptyForAnUnknownRoutingId() {
        MoneyMarketOrder other = clientOrder("PM-OTHER-1", PAR);
        other.assignRoutingId(RoutingId.fromClientOrderId(other.getId()));
        repository.saveNewClientOrder(other);

        assertThat(lockedClientRead(RoutingId.fromClientOrderId(UUID.randomUUID()))).isEmpty();
    }

    private Optional<MoneyMarketOrder> lockedClientRead(RoutingId routingId) {
        return transaction.execute(status -> repository.findRoutedClientOrderByRoutingIdForUpdate(routingId));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static MoneyMarketOrder clientOrder(String externalReference, LegalEntityCode legalEntityCode) {
        return MoneyMarketOrder.create(
                new ExternalOrderReference(externalReference),
                legalEntityCode,
                OrderType.TERM,
                OrderOperation.SUBSCRIPTION,
                new PortfolioNumber("PF-001"),
                "EUR",
                new BigDecimal("1000000.00"),
                TODAY.plusDays(2),
                new BigDecimal("3.25"),
                Tenor._3M,
                null,
                null,
                "BNPPAR",
                "BNP via LOC",
                TODAY);
    }
}
