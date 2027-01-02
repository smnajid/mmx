package com.mmx.order.application.service;

import com.mmx.order.application.port.in.AcceptRoutedHubOrderUseCase;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.CrossOrgMembershipPort;
import com.mmx.order.application.port.out.DelegatedGrantRepository;
import com.mmx.order.application.port.out.InstitutionRepository;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RoutedOrderDecisions;
import com.mmx.order.application.port.out.RoutingOutcomeOutbox;
import com.mmx.order.domain.exception.CrossOrgMembershipException;
import com.mmx.order.domain.model.DelegatedGrantKey;
import com.mmx.order.domain.model.DelegatedInstitutionGrant;
import com.mmx.order.domain.model.Institution;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.RoutedHubOrderDraft;
import com.mmx.order.domain.policy.OrderAgainstInstitutionPolicy;
import com.mmx.order.domain.policy.NewBusinessPolicy;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Hub-deployment (LODH) leg-A inbound. The institution must be one of this hub's own native institutions. For
 * a Subscription or Increase, validates the originating client's active grant against the hub's own reference
 * data and refuses a hub institution closed to new business; a Decrease or Redemption skips both but still
 * needs the grant to exist (in any state). Every operation needs the hub institution's counterparty account for
 * the OrderType. On success creates the hub-side order in {@code RECEIVED}, storing the client counterparty
 * account snapshot read-only, and commits a leg-B {@code ACCEPTED} outbox row in the same transaction; on a
 * validation failure rejects, creating no order and emitting no event.
 *
 * <p>A value date before the hub's current date refuses every operation.
 *
 * <p>One decision per routed order: a repeat of an accepted request is answered from a read of the hub-side order.
 * Any other request is evaluated and its accept or refusal is recorded before anything else is written; when a
 * decision already stands, that one is the answer. The caller's transaction covers the decision, the order and the
 * outbox row.
 *
 * <p>Spec: {@code order-routing} — remote routed order intake at the hub.
 */
public final class AcceptRoutedHubOrderService implements AcceptRoutedHubOrderUseCase {

    private final LegalEntityCode hubLegalEntityCode;
    private final CrossOrgMembershipPort membershipPort;
    private final DelegatedGrantRepository delegatedGrantRepository;
    private final InstitutionRepository institutionRepository;
    private final OrderRepository orderRepository;
    private final RoutedOrderDecisions routedOrderDecisions;
    private final RoutingOutcomeOutbox routingOutcomeOutbox;
    private final Clock clock;

    public AcceptRoutedHubOrderService(
            LegalEntityCode hubLegalEntityCode,
            CrossOrgMembershipPort membershipPort,
            DelegatedGrantRepository delegatedGrantRepository,
            InstitutionRepository institutionRepository,
            OrderRepository orderRepository,
            RoutedOrderDecisions routedOrderDecisions,
            RoutingOutcomeOutbox routingOutcomeOutbox,
            Clock clock) {
        this.hubLegalEntityCode = Objects.requireNonNull(hubLegalEntityCode, "hubLegalEntityCode");
        this.membershipPort = Objects.requireNonNull(membershipPort, "membershipPort");
        this.delegatedGrantRepository = Objects.requireNonNull(delegatedGrantRepository, "delegatedGrantRepository");
        this.institutionRepository = Objects.requireNonNull(institutionRepository, "institutionRepository");
        this.orderRepository = Objects.requireNonNull(orderRepository, "orderRepository");
        this.routedOrderDecisions = Objects.requireNonNull(routedOrderDecisions, "routedOrderDecisions");
        this.routingOutcomeOutbox = Objects.requireNonNull(routingOutcomeOutbox, "routingOutcomeOutbox");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public RemoteRoutingResponse accept(
            RemoteRoutingRequest request, LegalEntityCode provenOriginatingLegalEntityCode) {
        Objects.requireNonNull(request, "request must not be null");
        Objects.requireNonNull(provenOriginatingLegalEntityCode, "provenOriginatingLegalEntityCode must not be null");

        if (!membershipPort.isRemoteTradingClientOfThisHub(provenOriginatingLegalEntityCode)) {
            throw new CrossOrgMembershipException(provenOriginatingLegalEntityCode);
        }

        // Before any validation: a later reference data change must not turn an order the hub already holds into a
        // refusal. This also answers for orders accepted before decisions were recorded.
        Optional<MoneyMarketOrder> held = orderRepository.findHubOrderByOriginatingAndRoutingId(
                provenOriginatingLegalEntityCode, request.routingId());
        if (held.isPresent()) {
            return new RemoteRoutingResponse.Accept(held.get().getCreatedAt());
        }

        // Only this hub's own native institutions can be traded on leg A (never another LegalEntity's row).
        Optional<Institution> institution =
                institutionRepository
                        .findByInstitutionCode(request.institutionCode())
                        .filter(i -> !i.isOnboarded() && hubLegalEntityCode.equals(i.getOwningLegalEntityCode()));
        Instant now = clock.now();
        RemoteRoutingResponse decision =
                refusal(request, provenOriginatingLegalEntityCode, institution)
                        .<RemoteRoutingResponse>map(RemoteRoutingResponse.Reject::new)
                        .orElseGet(() -> new RemoteRoutingResponse.Accept(now));

        // Recorded before the order is saved: two accepts would otherwise collide on the order's unique index,
        // which leaves the transaction rollback-only and the loser without an answer.
        Optional<RemoteRoutingResponse> standing =
                routedOrderDecisions.recordUnlessDecided(
                        provenOriginatingLegalEntityCode, request.routingId(), decision, now);
        if (standing.isPresent()) {
            return standing.get();
        }
        if (decision.isAccepted()) {
            MoneyMarketOrder saved = orderRepository.save(
                    MoneyMarketOrder.createHubSideFromRouting(
                            toDraft(request, provenOriginatingLegalEntityCode, institution.orElseThrow().getDisplayName()),
                            clock.today()));
            routingOutcomeOutbox.scheduleAccepted(saved, now);
        }
        return decision;
    }

    /** Why the request is refused, or empty when it is accepted. */
    private Optional<String> refusal(
            RemoteRoutingRequest request, LegalEntityCode client, Optional<Institution> institution) {
        if (request.valueDate().isBefore(clock.today())) {
            return Optional.of("Value date " + request.valueDate() + " has passed");
        }
        if (institution.isEmpty()) {
            return Optional.of("Unknown institution: " + request.institutionCode());
        }
        Optional<String> refusal =
                OrderAgainstInstitutionPolicy.refusal(institution.get(), request.orderOperation(), request.orderType());
        if (refusal.isPresent()) {
            return refusal;
        }
        if (!isPermittedByGrant(request, client)) {
            return Optional.of("Delegated grant validation failed for ("
                    + request.institutionCode() + ", " + client + ", " + request.currency() + ")");
        }
        return Optional.empty();
    }

    /**
     * A Subscription or Increase needs the active grant covering the term. A Decrease or Redemption needs only
     * that the grant exists, in any state: a revoked grant still services existing contracts, but an institution
     * never granted to this client cannot be traded at all.
     */
    private boolean isPermittedByGrant(RemoteRoutingRequest request, LegalEntityCode client) {
        Optional<DelegatedInstitutionGrant> grant =
                delegatedGrantRepository.findByKey(
                        new DelegatedGrantKey(request.institutionCode(), client, request.currency()));
        if (!NewBusinessPolicy.addsExposure(request.orderOperation())) {
            return grant.isPresent();
        }
        return grant.isPresent() && grant.get().isActive() && isRequestedTenorOrNoticeCoveredBy(grant.get(), request);
    }

    private static boolean isRequestedTenorOrNoticeCoveredBy(DelegatedInstitutionGrant grant, RemoteRoutingRequest request) {
        return switch (request.orderType()) {
            case TERM -> request.tenor() != null && grant.getEnabledTenors().contains(request.tenor());
            case ON_CALL -> request.noticePeriod() != null
                    && grant.getEnabledNoticePeriods().contains(request.noticePeriod());
        };
    }

    private RoutedHubOrderDraft toDraft(
            RemoteRoutingRequest request, LegalEntityCode provenOriginatingLegalEntityCode, String counterparty) {
        return new RoutedHubOrderDraft(
                hubLegalEntityCode,
                request.portfolioNumber(),
                request.institutionCode(),
                counterparty,
                request.currency(),
                request.amount(),
                request.valueDate(),
                request.orderType(),
                request.orderOperation(),
                request.tenor(),
                request.noticePeriod(),
                request.minimumRate(),
                request.sourceContractNumber(),
                request.routingId(),
                provenOriginatingLegalEntityCode,
                request.originatingExternalOrderReference(),
                request.clientCounterpartyAccount());
    }
}
