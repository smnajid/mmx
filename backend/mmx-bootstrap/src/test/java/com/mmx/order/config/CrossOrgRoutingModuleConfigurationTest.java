package com.mmx.order.config;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Fail-fast wiring of the leg-B listener container factory (spec {@code order-routing}, leg-B consumer): with the
 * consumer enabled, a missing dead-letter topic stops the deployment instead of letting a poison record loop or
 * be dropped silently. The bean method is called directly: no Spring context.
 */
@Tag("fast")
class CrossOrgRoutingModuleConfigurationTest {

    private final CrossOrgRoutingModuleConfiguration configuration = new CrossOrgRoutingModuleConfiguration();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-17T10:00:00Z"), ZoneOffset.UTC);

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void listenerContainerFactory_refusesToStart_whenDeadLetterTopicIsBlank(String deadLetterTopic) {
        assertThatThrownBy(() -> factory(deadLetterTopic))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("mmx.cross-org.dead-letter-topic");
    }

    @Test
    void listenerContainerFactory_isBuilt_whenDeadLetterTopicIsSet() {
        assertThat(factory("mmx.routed-order-outcome.LODH.dlq.CGEG")).isNotNull();
    }

    @SuppressWarnings("unchecked")
    private ConcurrentKafkaListenerContainerFactory<Object, Object> factory(String deadLetterTopic) {
        var props = new CrossOrgRoutingProperties(
                "client", null, null, null, null, null, false, null, null, 3, deadLetterTopic);
        return configuration.routingOutcomeKafkaListenerContainerFactory(
                mock(ConsumerFactory.class), mock(KafkaTemplate.class), props, clock);
    }
}
