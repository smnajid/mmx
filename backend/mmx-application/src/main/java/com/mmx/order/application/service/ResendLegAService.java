package com.mmx.order.application.service;

import com.mmx.order.application.port.in.ResendLegAUseCase;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.LegARequestOutbox.Claim;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.UnitOfWork;
import com.mmx.order.domain.exception.OrderNotFoundException;
import com.mmx.order.domain.model.OrderStatus;

import java.util.Objects;
import java.util.Optional;

/**
 * Takes one due request at a time: the claim is committed in its own unit of work, then the request is sent
 * through {@link LegAHandshake}. Attempts, age and the awaiting-hub threshold never end resending; only an
 * answer, or an order that has left {@code RECEIVED}, does. An unanswered request has already been
 * rescheduled by its claim, so it does not hold up the next one. A claim the circuit did not let out is handed
 * back and ends the batch: that request keeps its turn and is the next one tried, so a request that keeps going
 * unanswered cannot take every probe.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order.
 */
public final class ResendLegAService implements ResendLegAUseCase {

    private final LegARequestOutbox legARequestOutbox;
    private final OrderRepository orderRepository;
    private final LegAHandshake legAHandshake;
    private final UnitOfWork unitOfWork;
    private final Clock clock;

    public ResendLegAService(
            LegARequestOutbox legARequestOutbox,
            OrderRepository orderRepository,
            LegAHandshake legAHandshake,
            UnitOfWork unitOfWork,
            Clock clock) {
        this.legARequestOutbox = Objects.requireNonNull(legARequestOutbox);
        this.orderRepository = Objects.requireNonNull(orderRepository);
        this.legAHandshake = Objects.requireNonNull(legAHandshake);
        this.unitOfWork = Objects.requireNonNull(unitOfWork);
        this.clock = Objects.requireNonNull(clock);
    }

    @Override
    public void resendDue(int maxRequests) {
        for (int handled = 0; handled < maxRequests; handled++) {
            Optional<Claim> due = unitOfWork.execute(() -> legARequestOutbox.claimNextDue(clock.now()));
            if (due.isEmpty() || sendingIsSuspended(due.get())) {
                return;
            }
        }
    }

    /** Leg B may have closed the wait since the request was stored; then nothing is sent. */
    private boolean sendingIsSuspended(Claim claimed) {
        OrderStatus status = orderRepository
                .findById(claimed.clientOrderId())
                .orElseThrow(() -> new OrderNotFoundException(claimed.clientOrderId()))
                .getStatus();
        if (status != OrderStatus.RECEIVED) {
            unitOfWork.run(() -> legARequestOutbox.close(claimed.request().routingId()));
            return false;
        }
        boolean notSent = legAHandshake.attempt(claimed.clientOrderId(), claimed.request())
                == LegAHandshake.Outcome.NOT_SENT;
        if (notSent) {
            unitOfWork.run(() -> legARequestOutbox.release(claimed));
        }
        return notSent;
    }
}
