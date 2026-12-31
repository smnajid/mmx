package com.mmx.order.application.service;

import com.mmx.order.application.port.out.AuditLogger;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.RemoteRoutingCircuitOpenException;
import com.mmx.order.application.port.out.RemoteRoutingGateway;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RemoteRoutingTransientFailureException;
import com.mmx.order.application.port.out.UnitOfWork;
import com.mmx.order.domain.exception.OrderNotFoundException;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderStatus;

import java.util.Objects;
import java.util.UUID;

/**
 * Sends one Leg A request and applies its answer: the only place where an answer changes a client-side order,
 * used by intake and by the resend.
 *
 * <p>The request is sent outside any transaction. The answer is applied in one unit of work that locks the
 * order, changes it only while it is still {@code RECEIVED}, and closes the stored request. A status set by
 * leg B therefore wins, also when both arrive at the same time. No answer changes nothing and leaves the
 * request to be resent.
 *
 * <p>Spec: {@code order-routing} — silence is never terminal for a remote client-side order; remote outcome
 * propagation to the client-side order.
 */
public final class LegAHandshake {

    /** What became of one attempt. */
    public enum Outcome {
        ANSWERED,
        UNANSWERED,
        /** Sending is suspended: nothing was sent, or the request that tripped the circuit went unanswered. */
        CIRCUIT_OPEN
    }

    private final RemoteRoutingGateway remoteRoutingGateway;
    private final OrderRepository orderRepository;
    private final LegARequestOutbox legARequestOutbox;
    private final UnitOfWork unitOfWork;
    private final AuditLogger auditLogger;
    private final Clock clock;

    public LegAHandshake(
            RemoteRoutingGateway remoteRoutingGateway,
            OrderRepository orderRepository,
            LegARequestOutbox legARequestOutbox,
            UnitOfWork unitOfWork,
            AuditLogger auditLogger,
            Clock clock) {
        this.remoteRoutingGateway = Objects.requireNonNull(remoteRoutingGateway);
        this.orderRepository = Objects.requireNonNull(orderRepository);
        this.legARequestOutbox = Objects.requireNonNull(legARequestOutbox);
        this.unitOfWork = Objects.requireNonNull(unitOfWork);
        this.auditLogger = Objects.requireNonNull(auditLogger);
        this.clock = Objects.requireNonNull(clock);
    }

    public Outcome attempt(UUID clientOrderId, RemoteRoutingRequest request) {
        RemoteRoutingResponse response;
        try {
            response = remoteRoutingGateway.route(request);
        } catch (RemoteRoutingCircuitOpenException suspended) {
            return Outcome.CIRCUIT_OPEN;
        } catch (RemoteRoutingTransientFailureException silence) {
            return Outcome.UNANSWERED;
        }
        unitOfWork.run(() -> apply(clientOrderId, request, response));
        return Outcome.ANSWERED;
    }

    private void apply(UUID clientOrderId, RemoteRoutingRequest request, RemoteRoutingResponse response) {
        MoneyMarketOrder order =
                orderRepository
                        .findByIdForUpdate(clientOrderId)
                        .orElseThrow(() -> new OrderNotFoundException(clientOrderId));
        if (order.getStatus() == OrderStatus.RECEIVED) {
            String event;
            if (response.isAccepted()) {
                order.markRouted(request.routingId(), clock.now());
                event = IntakeService.EVENT_ORDER_ROUTED;
            } else {
                order.rejectAsRoutingFailure(response.asReject().reason(), clock.now());
                event = IntakeService.EVENT_ORDER_ROUTING_REJECTED;
            }
            orderRepository.save(order);
            auditLogger.log(order.getId(), event, IntakeService.AUDIT_ACTOR_SYSTEM, clock.now());
        }
        legARequestOutbox.close(request.routingId());
    }
}
