package com.mmx.order.adapter.out.messaging;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * One tick of leg-A resending. When and where ticks happen: {@link LegAResendRelayScheduleTest}.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order.
 */
@Tag("fast")
class LegAResendRelayTest {

    @Test
    void a_tick_resends_at_most_20_due_requests() {
        List<Integer> resendCalls = new ArrayList<>();

        new LegAResendRelay(resendCalls::add).tick();

        assertThat(resendCalls).containsExactly(20);
    }
}
