package com.mmx.order.adapter.out.messaging;

import com.mmx.order.adapter.out.messaging.entity.RoutingOutcomeOutboxEntity;
import com.mmx.order.adapter.out.messaging.repository.SpringDataRoutingOutcomeOutboxRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Hub routing-outcome relay (spec {@code back-office-outbound-messaging}: "Routing-outcome relay retries
 * until published, in creation order"). The outbox table is modelled in memory so that ordering and
 * head-of-line behaviour are observable; time is a hand-driven {@link Clock}.
 */
@Tag("fast")
@ExtendWith(MockitoExtension.class)
class RoutingOutcomeRelayWorkerTest {

    private static final String TOPIC = "mmx.routed-order-outcome.LODH";
    private static final String PENDING = "PENDING";
    private static final String PUBLISHED = "PUBLISHED";
    private static final long INITIAL_BACKOFF_MS = 1_000L;
    private static final long MAX_BACKOFF_MS = 60_000L;
    private static final Instant T0 = Instant.parse("2026-12-17T10:00:00Z");

    @Mock
    SpringDataRoutingOutcomeOutboxRepository outboxRepository;

    @Mock
    KafkaTemplate<String, String> kafkaTemplate;

    private final MutableClock clock = new MutableClock(T0);
    private final List<RoutingOutcomeOutboxEntity> table = new ArrayList<>();
    private boolean brokerUp = true;

    RoutingOutcomeRelayWorker worker;

    @BeforeEach
    void setUp() {
        worker = new RoutingOutcomeRelayWorker(
                outboxRepository, kafkaTemplate, TOPIC, clock, INITIAL_BACKOFF_MS, MAX_BACKOFF_MS);
        lenient().when(outboxRepository.findByStatusOrderByCreatedAtAsc(eq(PENDING), any(Pageable.class)))
                .thenAnswer(inv -> {
                    Pageable page = inv.getArgument(1);
                    return table.stream()
                            .filter(r -> PENDING.equals(r.getStatus()))
                            .sorted(Comparator.comparing(RoutingOutcomeOutboxEntity::getCreatedAt))
                            .limit(page.getPageSize())
                            .toList();
                });
        lenient().when(kafkaTemplate.send(eq(TOPIC), anyString(), anyString()))
                .thenAnswer(inv -> brokerUp
                        ? CompletableFuture.completedFuture(mock(SendResult.class))
                        : CompletableFuture.failedFuture(new RuntimeException("broker unavailable")));
    }

    @Test
    void publish_success_publishes_keyed_by_originating_le_and_marks_row_published() {
        RoutingOutcomeOutboxEntity row = pendingRow("CGD", "ACCEPTED", T0);

        worker.drainPendingBatch(5);

        verify(kafkaTemplate).send(eq(TOPIC), eq("CGD"), anyString());
        assertThat(row.getStatus()).isEqualTo(PUBLISHED);
    }

    @ParameterizedTest
    @CsvSource({"0,60000", "-5,60000", "1000,999", "5000,1000"})
    void a_backoff_outside_1_le_initial_le_max_is_refused_at_construction(long initialMs, long maxMs) {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new RoutingOutcomeRelayWorker(
                                outboxRepository, kafkaTemplate, TOPIC, clock, initialMs, maxMs))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1 <= initial <= max");
    }

    @Test
    void equal_initial_and_max_backoff_is_accepted() {
        assertThat(new RoutingOutcomeRelayWorker(outboxRepository, kafkaTemplate, TOPIC, clock, 1L, 1L)).isNotNull();
    }

    @Test
    void empty_queue_publishes_nothing() {
        worker.drainPendingBatch(5);

        verify(kafkaTemplate, never()).send(anyString(), anyString(), anyString());
        verify(outboxRepository, never()).save(any());
    }

    @Test
    void publish_failure_increments_attempts_stamps_the_clock_and_row_stays_pending() {
        brokerUp = false;
        RoutingOutcomeOutboxEntity row = pendingRow("CGD", "EXECUTED", T0);

        worker.drainPendingBatch(5);

        assertThat(row.getStatus()).isEqualTo(PENDING);
        assertThat(row.getPublishAttempts()).isEqualTo(1);
        assertThat(row.getLastAttemptAt()).isEqualTo(T0);
    }

    @Test
    void publish_failure_never_marks_row_failed() {
        brokerUp = false;
        RoutingOutcomeOutboxEntity row = pendingRow("CGD", "CANCELLED", T0);

        // Far more failures than the old limit of 5, each at a moment the backoff has elapsed.
        for (int i = 0; i < 20; i++) {
            clock.advance(Duration.ofMillis(MAX_BACKOFF_MS));
            worker.drainPendingBatch(5);
        }

        assertThat(row.getStatus()).isEqualTo(PENDING);
        assertThat(row.getPublishAttempts()).isEqualTo(20);
        assertThat(row.getLastAttemptAt()).isEqualTo(clock.instant());
    }

    @Test
    void a_row_whose_backoff_has_not_elapsed_is_not_published_and_blocks_later_rows() {
        brokerUp = false;
        RoutingOutcomeOutboxEntity accepted = pendingRow("CGD", "ACCEPTED", T0);
        RoutingOutcomeOutboxEntity executed = pendingRow("CGD", "EXECUTED", T0.plusSeconds(1));
        worker.drainPendingBatch(5); // ACCEPTED fails at T0; its next attempt is due at T0 + 1 s
        brokerUp = true;

        clock.advance(Duration.ofMillis(INITIAL_BACKOFF_MS - 1));
        worker.drainPendingBatch(5);

        assertThat(accepted.getStatus()).isEqualTo(PENDING);
        assertThat(executed.getStatus()).as("a later outcome never overtakes an earlier one").isEqualTo(PENDING);
        assertThat(accepted.getPublishAttempts()).as("not retried before its backoff").isEqualTo(1);
        verify(kafkaTemplate, times(1)).send(eq(TOPIC), anyString(), anyString());
    }

    @Test
    void after_the_backoff_elapses_the_row_is_published_and_then_the_next_in_creation_order() {
        brokerUp = false;
        RoutingOutcomeOutboxEntity accepted = pendingRow("CGD", "ACCEPTED", T0);
        RoutingOutcomeOutboxEntity executed = pendingRow("CGD", "EXECUTED", T0.plusSeconds(1));
        worker.drainPendingBatch(5);
        brokerUp = true;

        clock.advance(Duration.ofMillis(INITIAL_BACKOFF_MS));
        worker.drainPendingBatch(5);

        assertThat(accepted.getStatus()).isEqualTo(PUBLISHED);
        assertThat(executed.getStatus()).isEqualTo(PUBLISHED);
    }

    @ParameterizedTest(name = "after {0} failed attempts the next attempt is due {1} ms later")
    @CsvSource({
            "1, 1000",
            "2, 2000",
            "3, 4000",
            "6, 32000",
            "7, 60000",
            "50, 60000",
            "500, 60000"
    })
    void the_delay_is_initial_times_two_to_the_attempts_minus_one_capped_at_the_maximum(
            int attempts, long expectedDelayMs) {
        RoutingOutcomeOutboxEntity row = pendingRow("CGD", "ACCEPTED", T0.minusSeconds(3_600));
        for (int i = 0; i < attempts; i++) {
            row.incrementPublishAttempts();
        }
        row.setLastAttemptAt(T0);

        clock.set(T0.plusMillis(expectedDelayMs - 1));
        worker.drainPendingBatch(1);
        assertThat(row.getStatus()).as("1 ms before due").isEqualTo(PENDING);

        clock.set(T0.plusMillis(expectedDelayMs));
        worker.drainPendingBatch(1);
        assertThat(row.getStatus()).as("exactly when due").isEqualTo(PUBLISHED);
    }

    private RoutingOutcomeOutboxEntity pendingRow(String originatingLe, String outcomeType, Instant createdAt) {
        RoutingOutcomeOutboxEntity row = new RoutingOutcomeOutboxEntity(
                UUID.randomUUID(),
                UUID.randomUUID(),
                originatingLe,
                UUID.randomUUID(),
                outcomeType,
                "{\"eventType\":\"RoutingOutcomeV1\",\"outcomeType\":\"" + outcomeType + "\"}",
                PENDING,
                createdAt);
        table.add(row);
        return row;
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        void set(Instant instant) {
            now = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
