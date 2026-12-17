package com.mmx.order.adapter.out.messaging;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;
import org.springframework.util.backoff.FixedBackOff;

import java.util.Map;
import java.util.function.BiFunction;

/**
 * Builds the leg-B consumer's {@link DefaultErrorHandler}: one back-off per failure class, so that no
 * outcome is ever silently skipped (Spring Kafka's default is 10 zero-delay attempts, then log and skip).
 *
 * <ul>
 *   <li>{@code PAIR_INTEGRITY}: fixed 1 s, recovered (dead-lettered) after {@code consumerMaxAttempts}.
 *   <li>{@code MALFORMED_PAYLOAD}: recovered on the first failure, no retry.
 *   <li>{@code TRANSIENT}: exponential from 1 s (x2), capped at 30 s (below {@code max.poll.interval.ms}),
 *       no attempt or elapsed limit: never recovered, never skipped. The partition waits.
 * </ul>
 */
public final class RoutingOutcomeErrorHandlers {

    static final long PAIR_INTEGRITY_RETRY_INTERVAL_MS = 1_000L;
    static final long TRANSIENT_INITIAL_INTERVAL_MS = 1_000L;
    static final double TRANSIENT_MULTIPLIER = 2.0;
    static final long TRANSIENT_MAX_INTERVAL_MS = 30_000L;

    private RoutingOutcomeErrorHandlers() {}

    public static DefaultErrorHandler create(ConsumerRecordRecoverer recoverer, int consumerMaxAttempts) {
        // The default BackOff must itself allow retries: Spring Kafka derives "no retries" from it and, if set,
        // recovers every record at once without consulting the per-record back-off function.
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, transientBackOff());
        handler.setBackOffFunction(backOffFunction(consumerMaxAttempts));
        // Spring Kafka treats some exceptions (e.g. message-conversion errors) as "fatal" and recovers them
        // at once, bypassing the back-off. Here only the classifier decides: nothing else may be dead-lettered.
        handler.setClassifications(Map.of(), true);
        return handler;
    }

    public static BiFunction<ConsumerRecord<?, ?>, Exception, BackOff> backOffFunction(int consumerMaxAttempts) {
        if (consumerMaxAttempts < 1) {
            throw new IllegalArgumentException("consumerMaxAttempts must be >= 1, was " + consumerMaxAttempts);
        }
        return (record, failure) -> switch (RoutingOutcomeFailureClassifier.classify(failure)) {
            case PAIR_INTEGRITY -> new FixedBackOff(PAIR_INTEGRITY_RETRY_INTERVAL_MS, consumerMaxAttempts - 1L);
            case MALFORMED_PAYLOAD -> new FixedBackOff(0L, 0L);
            case TRANSIENT -> transientBackOff();
        };
    }

    private static BackOff transientBackOff() {
        ExponentialBackOff backOff = new ExponentialBackOff(TRANSIENT_INITIAL_INTERVAL_MS, TRANSIENT_MULTIPLIER);
        backOff.setMaxInterval(TRANSIENT_MAX_INTERVAL_MS);
        return backOff;
    }
}
