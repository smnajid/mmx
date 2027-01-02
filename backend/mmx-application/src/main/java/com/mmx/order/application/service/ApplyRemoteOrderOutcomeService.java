package com.mmx.order.application.service;

import com.mmx.order.application.port.in.ApplyRemoteOrderOutcomeUseCase;
import com.mmx.order.application.port.in.RemoteOrderOutcome;
import com.mmx.order.application.port.out.OperationalSignalPort;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.ReferenceGenerator;
import com.mmx.order.application.port.out.UnitOfWork;
import com.mmx.order.domain.exception.InvalidStatusTransitionException;
import com.mmx.order.domain.exception.RoutedOrderPairIntegrityException;
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.RejectionOrigin;

import java.util.Objects;

/**
 * Client-deployment (e.g. CGEG) leg-B inbound: applies a {@link RemoteOrderOutcome} to the linked
 * client-side order of a remote routed pair. Spec: {@code order-routing} — silence is never
 * terminal; leg B is the authoritative lifecycle mirror.
 *
 * <p>Idempotent under at-least-once Kafka: a re-delivered outcome the order already reflects is a
 * no-op ack (the offset advances). {@code ACCEPTED} is a no-op once the order has left
 * {@code RECEIVED}; a terminal outcome is a no-op only when the order holds the <em>matching</em>
 * terminal — a mismatched terminal (or a terminal arriving before {@code ROUTED}) is a broken pair
 * and surfaces as {@link RoutedOrderPairIntegrityException} (no save), never a silent overwrite.
 *
 * <p>The order is read under a row lock and saved in the same unit of work, so an outcome is applied to the status
 * committed last, whatever leg A is doing at the same time. Leg B never brings back an order that leg A refused;
 * an {@code ACCEPTED} for one raises an operational signal, because the two sides disagree.
 */
public final class ApplyRemoteOrderOutcomeService implements ApplyRemoteOrderOutcomeUseCase {

    private final OrderRepository orderRepository;
    private final ReferenceGenerator referenceGenerator;
    private final UnitOfWork unitOfWork;
    private final OperationalSignalPort signalPort;

    public ApplyRemoteOrderOutcomeService(
            OrderRepository orderRepository,
            ReferenceGenerator referenceGenerator,
            UnitOfWork unitOfWork,
            OperationalSignalPort signalPort) {
        this.orderRepository = Objects.requireNonNull(orderRepository);
        this.referenceGenerator = Objects.requireNonNull(referenceGenerator);
        this.unitOfWork = Objects.requireNonNull(unitOfWork);
        this.signalPort = Objects.requireNonNull(signalPort);
    }

    @Override
    public void apply(RemoteOrderOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome must not be null");
        unitOfWork.run(() -> {
            MoneyMarketOrder client = loadClient(outcome);

            switch (outcome) {
                case RemoteOrderOutcome.Accepted a -> applyAccepted(client, a);
                case RemoteOrderOutcome.Executed e -> applyExecuted(client, e);
                case RemoteOrderOutcome.Cancelled c -> applyCancelled(client, c);
                case RemoteOrderOutcome.Rejected r -> applyRejected(client, r);
            }
        });
    }

    private void applyAccepted(MoneyMarketOrder client, RemoteOrderOutcome.Accepted a) {
        if (client.getStatus() != OrderStatus.RECEIVED) {
            // An unknown origin counts as a leg-A refusal: a needless warning is better than a missed one.
            if (client.getStatus() == OrderStatus.REJECTED && client.getRejectionOrigin() != RejectionOrigin.TRADER) {
                signalPort.emitAcceptedForRefusedOrder(a);
            }
            return;
        }
        client.applyAcceptedFromLegB(a.routingId(), a.acceptedAt());
        orderRepository.save(client);
    }

    private void applyExecuted(MoneyMarketOrder client, RemoteOrderOutcome.Executed e) {
        if (client.getStatus() == OrderStatus.EXECUTED) {
            return;
        }
        ContractNumber clientContract =
                client.getOrderOperation() == OrderOperation.SUBSCRIPTION
                        ? referenceGenerator.generateContractNumber()
                        : client.getSourceContractNumber();
        try {
            client.propagateExecutionFromHub(
                    e.hubExecution(), client.getCounterparty(), clientContract, e.executedAt());
        } catch (InvalidStatusTransitionException ex) {
            throw brokenPair(client, e, ex);
        }
        orderRepository.save(client);
    }

    private void applyCancelled(MoneyMarketOrder client, RemoteOrderOutcome.Cancelled c) {
        if (client.getStatus() == OrderStatus.CANCELLED) {
            return;
        }
        try {
            client.propagateCancelFromHub(c.cancelledAt());
        } catch (InvalidStatusTransitionException ex) {
            throw brokenPair(client, c, ex);
        }
        orderRepository.save(client);
    }

    private void applyRejected(MoneyMarketOrder client, RemoteOrderOutcome.Rejected r) {
        if (client.getStatus() == OrderStatus.REJECTED) {
            return;
        }
        String reason = r.reason() != null && !r.reason().isBlank() ? r.reason() : "Rejected at hub";
        try {
            client.propagateRejectFromHub(reason, r.rejectedAt());
        } catch (InvalidStatusTransitionException ex) {
            throw brokenPair(client, r, ex);
        }
        orderRepository.save(client);
    }

    private static RoutedOrderPairIntegrityException brokenPair(
            MoneyMarketOrder client, RemoteOrderOutcome outcome, InvalidStatusTransitionException cause) {
        RoutedOrderPairIntegrityException broken =
                new RoutedOrderPairIntegrityException(
                        "leg-B " + outcome.getClass().getSimpleName() + " cannot apply to client-side order in status "
                                + client.getStatus() + " for routing id " + outcome.routingId());
        broken.initCause(cause);
        return broken;
    }

    private MoneyMarketOrder loadClient(RemoteOrderOutcome outcome) {
        MoneyMarketOrder client =
                orderRepository
                        .findRoutedClientOrderByRoutingIdForUpdate(outcome.routingId())
                        .orElseThrow(
                                () ->
                                        new RoutedOrderPairIntegrityException(
                                                "No client-side order for routing id " + outcome.routingId()));
        if (!client.getLegalEntityCode().equals(outcome.originatingLegalEntityCode())) {
            throw new RoutedOrderPairIntegrityException(
                    "leg-B outcome originatingLegalEntityCode " + outcome.originatingLegalEntityCode()
                            + " does not match client-side order legal entity " + client.getLegalEntityCode()
                            + " for routing id " + outcome.routingId());
        }
        return client;
    }
}
