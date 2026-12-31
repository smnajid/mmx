package com.mmx.order.adapter.out.messaging;

import com.mmx.order.application.port.in.ResendLegAUseCase;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The tick that drives leg-A resending: on a client deployment only, on unless switched off.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order.
 */
@Tag("fast")
class LegAResendRelayTest {

    private final BlockingQueue<Integer> resendCalls = new LinkedBlockingQueue<>();

    @Test
    void a_client_deployment_resends_due_requests_on_a_schedule_by_default() throws Exception {
        try (var context = context(Map.of(
                "mmx.cross-org.role", "client",
                "mmx.leg-a.outbox.poll-interval-ms", "10"))) {

            assertThat(resendCalls.poll(2, TimeUnit.SECONDS)).as("batch size of the first tick").isEqualTo(20);
            assertThat(resendCalls.poll(2, TimeUnit.SECONDS)).as("batch size of the next tick").isEqualTo(20);
        }
    }

    @ParameterizedTest(name = "role={0} relay-enabled={1}")
    @CsvSource({"hub,true", ",true", "client,false"})
    void there_is_no_relay_on_other_deployments_or_when_switched_off(String role, String relayEnabled) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("mmx.leg-a.outbox.relay-enabled", relayEnabled);
        if (role != null) {
            properties.put("mmx.cross-org.role", role);
        }

        try (var context = context(properties)) {
            assertThat(context.getBeanNamesForType(LegAResendRelay.class)).isEmpty();
        }
    }

    private AnnotationConfigApplicationContext context(Map<String, Object> properties) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", properties));
        context.registerBean(ResendLegAUseCase.class, () -> resendCalls::add);
        context.register(Scheduling.class, LegAResendRelay.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    static class Scheduling {}
}
