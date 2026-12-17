package com.mmx.order.adapter.out.messaging;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Objects;

/**
 * Quarantines a leg-B record the consumer cannot apply on the consumer-owned dead-letter topic
 * ({@code mmx.routed-order-outcome.{hubOrgCode}.dlq.{consumerOrgCode}}, contract 007). Key and value are
 * copied verbatim; diagnostics travel as UTF-8 {@code mmx-dlq-*} string headers. Logs exactly one ERROR
 * line per dead-lettered record (failure class, source topic/partition/offset, attempts) and never the
 * payload. Only {@code PAIR_INTEGRITY} and {@code MALFORMED_PAYLOAD} are ever dead-lettered; a transient
 * failure reaching this recoverer is a wiring defect and is refused, so it is retried, not skipped.
 *
 * <p>The attempt count follows from the failure class, because the error handler recovers a record only
 * once its back-off is exhausted: {@code MALFORMED_PAYLOAD} after 1 attempt, {@code PAIR_INTEGRITY} after
 * {@code consumerMaxAttempts} ({@link RoutingOutcomeErrorHandlers}).
 */
public class RoutingOutcomeDeadLetterRecoverer implements ConsumerRecordRecoverer {

    private static final Logger log = LoggerFactory.getLogger(RoutingOutcomeDeadLetterRecoverer.class);

    private final DeadLetterPublishingRecoverer publisher;
    private final int consumerMaxAttempts;
    private final Clock clock;

    public RoutingOutcomeDeadLetterRecoverer(
            KafkaOperations<String, String> kafkaOperations,
            String deadLetterTopic,
            int consumerMaxAttempts,
            Clock clock) {
        Objects.requireNonNull(deadLetterTopic, "deadLetterTopic");
        this.consumerMaxAttempts = consumerMaxAttempts;
        this.clock = Objects.requireNonNull(clock, "clock");
        // Partition -1: the producer picks the partition from the key; the source partition is not copied.
        this.publisher = new DeadLetterPublishingRecoverer(
                kafkaOperations, (record, failure) -> new TopicPartition(deadLetterTopic, -1));
        this.publisher.setHeadersFunction(this::diagnosticHeaders);
    }

    @Override
    public void accept(ConsumerRecord<?, ?> record, Exception failure) {
        RoutingOutcomeFailureClass failureClass = RoutingOutcomeFailureClassifier.classify(failure);
        if (failureClass == RoutingOutcomeFailureClass.TRANSIENT) {
            throw new IllegalStateException("A transient failure must be retried, never dead-lettered", failure);
        }
        publisher.accept(record, failure);
        log.error(
                "Leg-B routed-order outcome dead-lettered: failureClass={} sourceTopic={} partition={} offset={} attempts={}",
                failureClass,
                record.topic(),
                record.partition(),
                record.offset(),
                attempts(failureClass));
    }

    private Headers diagnosticHeaders(ConsumerRecord<?, ?> record, Exception failure) {
        RoutingOutcomeFailureClass failureClass = RoutingOutcomeFailureClassifier.classify(failure);
        RecordHeaders headers = new RecordHeaders();
        add(headers, "mmx-dlq-failure-class", failureClass.name());
        add(headers, "mmx-dlq-failure-reason", reason(failure));
        add(headers, "mmx-dlq-source-topic", record.topic());
        add(headers, "mmx-dlq-source-partition", Integer.toString(record.partition()));
        add(headers, "mmx-dlq-source-offset", Long.toString(record.offset()));
        add(headers, "mmx-dlq-attempts", Integer.toString(attempts(failureClass)));
        add(headers, "mmx-dlq-detected-at", clock.instant().toString());
        return headers;
    }

    private int attempts(RoutingOutcomeFailureClass failureClass) {
        return failureClass == RoutingOutcomeFailureClass.PAIR_INTEGRITY ? consumerMaxAttempts : 1;
    }

    /** The message of the classified exception, not of the container wrapper around it. */
    private static String reason(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof MalformedRoutingOutcomeException
                    || t instanceof com.mmx.order.domain.exception.RoutedOrderPairIntegrityException) {
                return String.valueOf(t.getMessage());
            }
        }
        return String.valueOf(failure.getMessage());
    }

    private static void add(Headers headers, String name, String value) {
        headers.add(name, value.getBytes(StandardCharsets.UTF_8));
    }
}
