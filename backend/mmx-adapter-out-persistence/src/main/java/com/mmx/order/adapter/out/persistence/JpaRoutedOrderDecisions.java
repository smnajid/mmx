package com.mmx.order.adapter.out.persistence;

import com.mmx.order.adapter.out.persistence.entity.RoutedOrderDecisionEntity;
import com.mmx.order.adapter.out.persistence.entity.RoutedOrderDecisionId;
import com.mmx.order.adapter.out.persistence.repository.SpringDataRoutedOrderDecisionRepository;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RoutedOrderDecisions;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.RoutingId;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * PostgreSQL-backed {@link RoutedOrderDecisions}. The insert decides, not a read: the primary key lets one decision
 * in, and a concurrent call for the same routed order waits for it. The standing decision is then read by a new
 * statement, which at READ COMMITTED sees the committed row.
 */
public class JpaRoutedOrderDecisions implements RoutedOrderDecisions {

    private static final String ACCEPTED = "ACCEPTED";
    private static final String REFUSED = "REFUSED";

    private final SpringDataRoutedOrderDecisionRepository repository;

    public JpaRoutedOrderDecisions(SpringDataRoutedOrderDecisionRepository repository) {
        this.repository = repository;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<RemoteRoutingResponse> recordUnlessDecided(
            LegalEntityCode originatingLegalEntityCode,
            RoutingId routingId,
            RemoteRoutingResponse decision,
            Instant decidedAt) {
        int inserted = repository.insertIfAbsent(
                originatingLegalEntityCode.value(),
                routingId.value(),
                decision.isAccepted() ? ACCEPTED : REFUSED,
                decision.isAccepted() ? null : decision.asReject().reason(),
                decidedAt);
        if (inserted == 1) {
            return Optional.empty();
        }
        RoutedOrderDecisionEntity standing = repository
                .findById(new RoutedOrderDecisionId(originatingLegalEntityCode.value(), routingId.value()))
                .orElseThrow();
        return Optional.of(
                ACCEPTED.equals(standing.getDecision())
                        ? new RemoteRoutingResponse.Accept(standing.getDecidedAt())
                        : new RemoteRoutingResponse.Reject(standing.getReason()));
    }
}
