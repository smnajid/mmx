package com.mmx.order.adapter.out.messaging;

import com.mmx.order.domain.exception.RoutedOrderPairIntegrityException;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.messaging.converter.MessageConversionException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.BackOffExecution;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Leg-B consumer failure classes (spec {@code order-routing}: "Leg-B outcome failures are classified,
 * quarantined or retried"). Pure JVM: no broker, no container.
 */
@Tag("fast")
class RoutingOutcomeFailureClassifierTest {

    private static final long SECOND = 1_000L;
    private static final ConsumerRecord<String, String> RECORD = new ConsumerRecord<>("t", 0, 7L, "CGD", "{}");

    private final BiFunction<ConsumerRecord<?, ?>, Exception, BackOff> backOffFunction =
            RoutingOutcomeErrorHandlers.backOffFunction(3);

    // ── classification ──────────────────────────────────────────────────────

    @Test
    void pair_integrity_violation_is_pair_integrity() {
        assertThat(RoutingOutcomeFailureClassifier.classify(new RoutedOrderPairIntegrityException("no client order")))
                .isEqualTo(RoutingOutcomeFailureClass.PAIR_INTEGRITY);
    }

    @Test
    void malformed_payload_is_malformed_payload() {
        assertThat(RoutingOutcomeFailureClassifier.classify(new MalformedRoutingOutcomeException("bad")))
                .isEqualTo(RoutingOutcomeFailureClass.MALFORMED_PAYLOAD);
    }

    @Test
    void classification_walks_the_cause_chain_through_the_listener_wrapper() {
        Exception wrapped = new ListenerExecutionFailedException(
                "Listener failed", new RoutedOrderPairIntegrityException("no client order"));
        Exception wrappedMalformed = new ListenerExecutionFailedException(
                "Listener failed", new RuntimeException("outer", new MalformedRoutingOutcomeException("bad")));

        assertThat(RoutingOutcomeFailureClassifier.classify(wrapped))
                .isEqualTo(RoutingOutcomeFailureClass.PAIR_INTEGRITY);
        assertThat(RoutingOutcomeFailureClassifier.classify(wrappedMalformed))
                .isEqualTo(RoutingOutcomeFailureClass.MALFORMED_PAYLOAD);
    }

    @Test
    void anything_else_is_transient() {
        assertThat(RoutingOutcomeFailureClassifier.classify(new DataAccessResourceFailureException("db down")))
                .isEqualTo(RoutingOutcomeFailureClass.TRANSIENT);
        assertThat(RoutingOutcomeFailureClassifier.classify(
                        new ListenerExecutionFailedException("w", new IllegalStateException("x"))))
                .isEqualTo(RoutingOutcomeFailureClass.TRANSIENT);
    }

    // ── back-off per class ──────────────────────────────────────────────────

    @Test
    void pair_integrity_retries_at_a_fixed_one_second_until_max_attempts_then_is_recovered() {
        BackOffExecution execution = backOffFunction
                .apply(RECORD, new ListenerExecutionFailedException("w", new RoutedOrderPairIntegrityException("x")))
                .start();

        // 3 attempts in total = the first delivery + 2 retries; the third failure is recovered.
        assertThat(execution.nextBackOff()).isEqualTo(SECOND);
        assertThat(execution.nextBackOff()).isEqualTo(SECOND);
        assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);
    }

    @Test
    void pair_integrity_attempt_limit_follows_the_configured_maximum() {
        BackOffExecution execution = RoutingOutcomeErrorHandlers.backOffFunction(1)
                .apply(RECORD, new RoutedOrderPairIntegrityException("x"))
                .start();

        assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);
    }

    @Test
    void malformed_payload_is_recovered_on_the_first_failure_with_no_retry() {
        BackOffExecution execution = backOffFunction
                .apply(RECORD, new ListenerExecutionFailedException("w", new MalformedRoutingOutcomeException("x")))
                .start();

        assertThat(execution.nextBackOff()).isEqualTo(BackOffExecution.STOP);
    }

    @Test
    void transient_failure_backs_off_exponentially_from_one_second_capped_at_thirty_and_never_stops() {
        BackOffExecution execution = backOffFunction
                .apply(RECORD, new DataAccessResourceFailureException("db down"))
                .start();

        assertThat(execution.nextBackOff()).isEqualTo(1 * SECOND);
        assertThat(execution.nextBackOff()).isEqualTo(2 * SECOND);
        assertThat(execution.nextBackOff()).isEqualTo(4 * SECOND);
        assertThat(execution.nextBackOff()).isEqualTo(8 * SECOND);
        assertThat(execution.nextBackOff()).isEqualTo(16 * SECOND);
        assertThat(execution.nextBackOff()).isEqualTo(30 * SECOND);
        for (int i = 0; i < 10_000; i++) {
            assertThat(execution.nextBackOff()).isEqualTo(30 * SECOND);
        }
    }

    @Test
    void attempt_limit_below_one_is_rejected() {
        assertThatThrownBy(() -> RoutingOutcomeErrorHandlers.backOffFunction(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void a_framework_fatal_exception_is_still_retried_never_recovered_on_the_spot() {
        ConsumerRecordRecovererSpy recoverer = new ConsumerRecordRecovererSpy();
        DefaultErrorHandler handler = RoutingOutcomeErrorHandlers.create(recoverer, 3);

        // Spring Kafka would call a message-conversion failure fatal and recover it at once.
        handler.handleOne(
                new ListenerExecutionFailedException("w", new MessageConversionException("cannot convert")),
                RECORD, mock(Consumer.class), mock(MessageListenerContainer.class));

        assertThat(recoverer.recovered).isEmpty();
    }

    private static final class ConsumerRecordRecovererSpy
            implements ConsumerRecordRecoverer {
        final List<ConsumerRecord<?, ?>> recovered = new ArrayList<>();

        @Override
        public void accept(ConsumerRecord<?, ?> record, Exception failure) {
            recovered.add(record);
        }
    }
}
