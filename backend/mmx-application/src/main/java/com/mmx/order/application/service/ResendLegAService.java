package com.mmx.order.application.service;

import com.mmx.order.application.port.in.ResendLegAUseCase;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.LegARequestOutbox.LegARequest;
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
 * rescheduled by its claim, so it does not hold up the next one.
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
            Optional<LegARequest> due = unitOfWork.execute(() -> legARequestOutbox.claimNextDue(clock.now()));
            if (due.isEmpty() || sendingIsSuspended(due.get())) {
                return;
            }
        }
    }

    /** Leg B may have closed the wait since the request was stored; then nothing is sent. */
    private boolean sendingIsSuspended(LegARequest claimed) {
        OrderStatus status = orderRepository
                .findById(claimed.clientOrderId())
                .orElseThrow(() -> new OrderNotFoundException(claimed.clientOrderId()))
                .getStatus();
        if (status != OrderStatus.RECEIVED) {
            unitOfWork.run(() -> legARequestOutbox.close(claimed.request().routingId()));
            return false;
        }
        return legAHandshake.attempt(claimed.clientOrderId(), claimed.request())
                == LegAHandshake.Outcome.CIRCUIT_OPEN;
    }
}
