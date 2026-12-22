package com.mmx.order.application.service;

import com.mmx.order.domain.model.OrderStatus;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("fast")
class HubResponsePolicyServiceTest {

    // Deliberately not the deployment defaults: the service must return what it was given.
    private static final Duration RECEIVED_THRESHOLD = Duration.ofMinutes(7);
    private static final Duration ROUTED_THRESHOLD = Duration.ofHours(3);

    private final HubResponsePolicyService service =
            new HubResponsePolicyService(new HubResponseThresholds(RECEIVED_THRESHOLD, ROUTED_THRESHOLD));

    @Test
    void received_isOverdueAfterTheConfiguredReceivedThreshold() {
        assertThat(service.overdueAfter(OrderStatus.RECEIVED)).contains(RECEIVED_THRESHOLD);
    }

    @Test
    void routed_isOverdueAfterTheConfiguredRoutedThreshold() {
        assertThat(service.overdueAfter(OrderStatus.ROUTED)).contains(ROUTED_THRESHOLD);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, mode = EnumSource.Mode.EXCLUDE, names = {"RECEIVED", "ROUTED"})
    void anyOtherStatus_hasNoThreshold(OrderStatus status) {
        assertThat(service.overdueAfter(status)).isEmpty();
    }
}
