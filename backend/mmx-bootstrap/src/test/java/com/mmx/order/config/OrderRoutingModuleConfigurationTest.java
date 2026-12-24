package com.mmx.order.config;

import com.mmx.order.application.port.in.HubResponsePolicyQuery;
import com.mmx.order.domain.model.OrderStatus;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Wiring of the awaiting-hub thresholds (spec {@code client-order-view}): the shipped {@code application.yml}
 * defaults reach the policy, and a deployment with an unusable threshold does not start. The YAML is bound and the
 * bean method is called directly: no Spring context.
 */
@Tag("fast")
class OrderRoutingModuleConfigurationTest {

    private final OrderRoutingModuleConfiguration configuration = new OrderRoutingModuleConfiguration();

    @Test
    void shippedDefaults_reachTheHubResponsePolicy() throws IOException {
        AwaitingHubProperties properties = boundFromApplicationYml();

        assertThat(properties)
                .isEqualTo(new AwaitingHubProperties(Duration.ofMinutes(5), Duration.ofHours(4)));
        HubResponsePolicyQuery policy = configuration.hubResponsePolicyQuery(properties);
        assertThat(policy.overdueAfter(OrderStatus.RECEIVED)).contains(Duration.ofMinutes(5));
        assertThat(policy.overdueAfter(OrderStatus.ROUTED)).contains(Duration.ofHours(4));
    }

    @ParameterizedTest
    @CsvSource({
        "     , PT4H , mmx.routing.awaiting-hub.received-overdue-after",
        "PT0S , PT4H , mmx.routing.awaiting-hub.received-overdue-after",
        "PT5M ,      , mmx.routing.awaiting-hub.routed-overdue-after",
        "PT5M , -PT1S, mmx.routing.awaiting-hub.routed-overdue-after"
    })
    void hubResponsePolicy_refusesToStart_whenAThresholdIsMissingOrNotPositive(
            Duration received, Duration routed, String property) {
        var properties = new AwaitingHubProperties(received, routed);

        assertThatThrownBy(() -> configuration.hubResponsePolicyQuery(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(property);
    }

    private static AwaitingHubProperties boundFromApplicationYml() throws IOException {
        var sources = new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"));
        return new Binder(ConfigurationPropertySources.from(sources))
                .bindOrCreate("mmx.routing.awaiting-hub", AwaitingHubProperties.class);
    }
}
