package com.mmx.order.config;

import com.mmx.order.application.port.out.RemoteRoutingCircuitPolicy;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Wiring of the cross-org module without a Spring context: the bean methods are called directly.
 *
 * <ul>
 *   <li>Fail-fast leg-B listener container factory (spec {@code order-routing}, leg-B consumer): with the consumer
 *       enabled, a missing dead-letter topic stops the deployment instead of letting a poison record loop or be
 *       dropped silently.
 *   <li>The shipped leg-A circuit-breaker and resend settings reach their consumers; no other test loads the
 *       {@code cgeg} profile.
 * </ul>
 */
@Tag("fast")
class CrossOrgRoutingModuleConfigurationTest {

    private final CrossOrgRoutingModuleConfiguration configuration = new CrossOrgRoutingModuleConfiguration();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-17T10:00:00Z"), ZoneOffset.UTC);

    @Test
    void shippedCgegProfile_configuresTheLegACircuit() throws IOException {
        CrossOrgRoutingProperties props = bind("application-cgeg.yml", "mmx.cross-org", CrossOrgRoutingProperties.class);

        assertThat(configuration.remoteRoutingCircuitPolicy(props))
                .isEqualTo(new RemoteRoutingCircuitPolicy(5, Duration.ofSeconds(30)));
    }

    @Test
    void shippedDefaults_resendAnUnansweredRequestAfter15sUpTo60s() throws IOException {
        LegAOutboxDefaults defaults = bind("application.yml", "mmx.leg-a.outbox", LegAOutboxDefaults.class);

        assertThat(defaults).isEqualTo(new LegAOutboxDefaults(true, 15_000, 60_000, 1_000));
    }

    record LegAOutboxDefaults(
            boolean relayEnabled, long initialBackoffMs, long maxBackoffMs, long pollIntervalMs) {}

    private static <T> T bind(String resource, String prefix, Class<T> type) throws IOException {
        var sources = new YamlPropertySourceLoader().load(resource, new ClassPathResource(resource));
        return new Binder(ConfigurationPropertySources.from(sources)).bind(prefix, type).get();
    }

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
