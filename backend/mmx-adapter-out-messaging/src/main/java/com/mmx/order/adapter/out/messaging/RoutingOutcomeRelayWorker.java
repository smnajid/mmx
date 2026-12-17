package com.mmx.order.adapter.out.messaging;

import com.mmx.order.adapter.out.messaging.entity.RoutingOutcomeOutboxEntity;
import com.mmx.order.adapter.out.messaging.repository.SpringDataRoutingOutcomeOutboxRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Hub-side leg-B relay: publishes routed-order-outcome outbox rows in creation order and never gives up.
 * A failed publish leaves the row {@code PENDING} (attempt count and attempt time recorded); the oldest
 * row is retried after {@code min(initial * 2^(attempts-1), max)}, and while it waits nothing behind it is
 * published, so an outcome never overtakes an earlier one for the same pair. There is no {@code FAILED}
 * state (unlike the back-office handoff relay): silence is never terminal.
 */
@Service
@ConditionalOnProperty(
        prefix = "mmx.cross-org",
        name = "role",
        havingValue = "hub")
public class RoutingOutcomeRelayWorker {

    private static final Logger log = LoggerFactory.getLogger(RoutingOutcomeRelayWorker.class);

    static final String PENDING = "PENDING";
    static final String PUBLISHED = "PUBLISHED";

    private final SpringDataRoutingOutcomeOutboxRepository outboxRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final RoutingOutcomeRelayWorker transactionalDelegateOrNullForTests;

    private final String topic;
    private final Clock clock;
    private final long initialBackoffMs;
    private final long maxBackoffMs;

    @Autowired
    public RoutingOutcomeRelayWorker(
            SpringDataRoutingOutcomeOutboxRepository outboxRepository,
            KafkaTemplate<String, String> kafkaTemplate,
            @Value("${mmx.cross-org.outcome-topic:mmx.routed-order-outcome.unconfigured}") String topic,
            Clock clock,
            @Value("${mmx.routing-outcome.outbox.initial-backoff-ms:1000}") long initialBackoffMs,
            @Value("${mmx.routing-outcome.outbox.max-backoff-ms:60000}") long maxBackoffMs,
            @Lazy RoutingOutcomeRelayWorker transactionalDelegate) {
        if (initialBackoffMs < 1 || maxBackoffMs < initialBackoffMs) {
            throw new IllegalArgumentException(
                    "routing-outcome backoff needs 1 <= initial <= max, was initial=" + initialBackoffMs
                            + " max=" + maxBackoffMs);
        }
        this.outboxRepository = outboxRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
        this.clock = clock;
        this.initialBackoffMs = initialBackoffMs;
        this.maxBackoffMs = maxBackoffMs;
        this.transactionalDelegateOrNullForTests = transactionalDelegate;
    }

    public RoutingOutcomeRelayWorker(
            SpringDataRoutingOutcomeOutboxRepository outboxRepository,
            KafkaTemplate<String, String> kafkaTemplate,
            String topic,
            Clock clock,
            long initialBackoffMs,
            long maxBackoffMs) {
        this(outboxRepository, kafkaTemplate, topic, clock, initialBackoffMs, maxBackoffMs, null);
    }

    public void drainPendingBatch(int maxIterations) {
        RoutingOutcomeRelayWorker executor =
                transactionalDelegateOrNullForTests != null ? transactionalDelegateOrNullForTests : this;
        for (int i = 0; i < maxIterations; i++) {
            if (!executor.processOnePendingRow()) {
                break;
            }
        }
    }

    /**
     * Handles the oldest {@code PENDING} row only. Returns {@code false} when there is none or it is not due
     * yet, which ends the batch (head-of-line: nothing may overtake it).
     */
    @Transactional
    public boolean processOnePendingRow() {
        List<RoutingOutcomeOutboxEntity> rows =
                outboxRepository.findByStatusOrderByCreatedAtAsc(PENDING, PageRequest.of(0, 1));
        if (rows.isEmpty()) {
            return false;
        }
        RoutingOutcomeOutboxEntity row = rows.get(0);
        if (!isDue(row)) {
            return false;
        }
        tryPublish(row);
        return true;
    }

    private boolean isDue(RoutingOutcomeOutboxEntity row) {
        if (row.getPublishAttempts() == 0 || row.getLastAttemptAt() == null) {
            return true;
        }
        Instant dueAt = row.getLastAttemptAt().plus(backoff(row.getPublishAttempts()));
        return !clock.instant().isBefore(dueAt);
    }

    /** {@code min(initial * 2^(attempts-1), max)}, computed without overflow for any attempt count. */
    private Duration backoff(int attempts) {
        long delayMs = initialBackoffMs;
        for (int i = 1; i < attempts && delayMs < maxBackoffMs; i++) {
            delayMs *= 2;
        }
        return Duration.ofMillis(Math.min(delayMs, maxBackoffMs));
    }

    private void tryPublish(RoutingOutcomeOutboxEntity row) {
        String key = row.getOriginatingLegalEntityCode();
        try {
            kafkaTemplate
                    .send(topic, key, row.getPayload())
                    .get(30, TimeUnit.SECONDS);
            row.setStatus(PUBLISHED);
            outboxRepository.save(row);
        } catch (Exception ex) {
            handlePublishFailure(row, ex);
        }
    }

    private void handlePublishFailure(RoutingOutcomeOutboxEntity row, Exception ex) {
        row.incrementPublishAttempts();
        row.setLastAttemptAt(clock.instant());
        log.warn(
                "Routing-outcome Kafka publish failed for originatingLe={} routingId={} attempt={}, retrying: {}",
                row.getOriginatingLegalEntityCode(),
                row.getRoutingId(),
                row.getPublishAttempts(),
                ex.toString());
        outboxRepository.save(row);
    }
}
