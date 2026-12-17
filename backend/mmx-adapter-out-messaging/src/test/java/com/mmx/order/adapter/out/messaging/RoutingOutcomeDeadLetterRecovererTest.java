package com.mmx.order.adapter.out.messaging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mmx.order.domain.exception.RoutedOrderPairIntegrityException;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.support.SendResult;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Leg-B dead-letter recoverer (spec {@code back-office-outbound-messaging}: dead-letter channel; spec
 * {@code order-routing}: one ERROR line per dead-lettered record, never the payload). The broker is a
 * mocked {@link KafkaOperations}.
 */
@Tag("fast")
class RoutingOutcomeDeadLetterRecovererTest {

    private static final String DLQ = "mmx.routed-order-outcome.LODH.dlq.CGEG";
    private static final String SOURCE_TOPIC = "mmx.routed-order-outcome.LODH";
    private static final Instant NOW = Instant.parse("2026-12-17T10:15:30Z");
    private static final String SECRET_PAYLOAD = "{\"secret\":\"do-not-log-this-amount-9999\"}";

    @SuppressWarnings("unchecked")
    private final KafkaOperations<String, String> kafka = mock(KafkaOperations.class);

    private final Logger recovererLogger = (Logger) LoggerFactory.getLogger(RoutingOutcomeDeadLetterRecoverer.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    private RoutingOutcomeDeadLetterRecoverer recoverer;

    @BeforeEach
    void setUp() {
        recoverer = new RoutingOutcomeDeadLetterRecoverer(kafka, DLQ, 3, Clock.fixed(NOW, ZoneOffset.UTC));
        logs.start();
        recovererLogger.addAppender(logs);
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
    }

    @AfterEach
    void tearDown() {
        recovererLogger.detachAppender(logs);
    }

    @Test
    void publishes_to_the_configured_topic_with_partition_chosen_by_the_key_and_original_key_and_value() {
        recoverer.accept(record(5, 42L, "CGD", SECRET_PAYLOAD), pairIntegrity());

        ProducerRecord<String, String> sent = sent();
        assertThat(sent.topic()).isEqualTo(DLQ);
        assertThat(sent.partition()).as("partition is chosen by the key, not copied from the source").isNull();
        assertThat(sent.key()).isEqualTo("CGD");
        assertThat(sent.value()).isEqualTo(SECRET_PAYLOAD);
    }

    @Test
    void a_pair_integrity_record_carries_its_diagnostic_headers() {
        recoverer.accept(record(5, 42L, "CGD", SECRET_PAYLOAD), pairIntegrity());

        ProducerRecord<String, String> sent = sent();
        assertThat(header(sent, "mmx-dlq-failure-class")).isEqualTo("PAIR_INTEGRITY");
        assertThat(header(sent, "mmx-dlq-failure-reason")).isEqualTo("no client-side order for routingId r-1");
        assertThat(header(sent, "mmx-dlq-source-topic")).isEqualTo(SOURCE_TOPIC);
        assertThat(header(sent, "mmx-dlq-source-partition")).isEqualTo("5");
        assertThat(header(sent, "mmx-dlq-source-offset")).isEqualTo("42");
        assertThat(header(sent, "mmx-dlq-attempts")).isEqualTo("3");
        assertThat(header(sent, "mmx-dlq-detected-at")).isEqualTo("2026-12-17T10:15:30Z");
    }

    @Test
    void a_malformed_record_is_attributed_one_attempt() {
        recoverer.accept(
                record(0, 1L, null, "{not json"),
                new ListenerExecutionFailedException("w", new MalformedRoutingOutcomeException("bad payload")));

        ProducerRecord<String, String> sent = sent();
        assertThat(header(sent, "mmx-dlq-failure-class")).isEqualTo("MALFORMED_PAYLOAD");
        assertThat(header(sent, "mmx-dlq-attempts")).isEqualTo("1");
        assertThat(header(sent, "mmx-dlq-failure-reason")).isEqualTo("bad payload");
        assertThat(sent.key()).isNull();
        assertThat(sent.value()).isEqualTo("{not json");
    }

    @Test
    void logs_exactly_one_error_line_without_the_payload() {
        recoverer.accept(record(5, 42L, "CGD", SECRET_PAYLOAD), pairIntegrity());

        List<ILoggingEvent> errors = logs.list.stream().filter(e -> e.getLevel() == Level.ERROR).toList();
        assertThat(logs.list).hasSize(1);
        assertThat(errors).hasSize(1);
        String line = errors.get(0).getFormattedMessage();
        assertThat(line)
                .contains("PAIR_INTEGRITY")
                .contains(SOURCE_TOPIC)
                .contains("partition=5")
                .contains("offset=42")
                .contains("attempts=3")
                .doesNotContain("secret")
                .doesNotContain("9999");
        assertThat(errors.get(0).getThrowableProxy()).as("no stack trace, which could echo payload text").isNull();
    }

    @Test
    void a_transient_failure_is_never_dead_lettered() {
        assertThatThrownBy(() -> recoverer.accept(
                        record(0, 1L, "CGD", SECRET_PAYLOAD), new DataAccessResourceFailureException("db down")))
                .isInstanceOf(IllegalStateException.class);

        verify(kafka, never()).send(any(ProducerRecord.class));
        assertThat(logs.list).isEmpty();
    }

    @Test
    void logs_nothing_when_the_dead_letter_publish_fails() {
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));

        assertThatThrownBy(() -> recoverer.accept(record(5, 42L, "CGD", SECRET_PAYLOAD), pairIntegrity()))
                .isInstanceOf(RuntimeException.class);

        assertThat(logs.list).as("the record was not quarantined, so no 'dead-lettered' line").isEmpty();
    }

    private ProducerRecord<String, String> sent() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(captor.capture());
        return captor.getValue();
    }

    private static String header(ProducerRecord<?, ?> record, String name) {
        var header = record.headers().lastHeader(name);
        assertThat(header).as("header " + name).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8);
    }

    private static ConsumerRecord<String, String> record(int partition, long offset, String key, String value) {
        return new ConsumerRecord<>(SOURCE_TOPIC, partition, offset, key, value);
    }

    private static Exception pairIntegrity() {
        return new ListenerExecutionFailedException(
                "Listener failed", new RoutedOrderPairIntegrityException("no client-side order for routingId r-1"));
    }
}
