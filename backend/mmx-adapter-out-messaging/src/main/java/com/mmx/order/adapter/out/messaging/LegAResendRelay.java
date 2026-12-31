package com.mmx.order.adapter.out.messaging;

import com.mmx.order.application.port.in.ResendLegAUseCase;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Client-side leg-A relay: each tick resends the stored requests that are due. Unlike the leg-B relay it
 * keeps no order between requests, so one unanswered request never holds up another.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order.
 */
@Component
@ConditionalOnProperty(
        prefix = "mmx.cross-org",
        name = "role",
        havingValue = "client")
@ConditionalOnProperty(
        prefix = "mmx.leg-a.outbox",
        name = "relay-enabled",
        havingValue = "true",
        matchIfMissing = true)
public class LegAResendRelay {

    private final ResendLegAUseCase resendLegA;

    public LegAResendRelay(ResendLegAUseCase resendLegA) {
        this.resendLegA = resendLegA;
    }

    @Scheduled(fixedDelayString = "${mmx.leg-a.outbox.poll-interval-ms:1000}")
    public void tick() {
        resendLegA.resendDue(20);
    }
}
