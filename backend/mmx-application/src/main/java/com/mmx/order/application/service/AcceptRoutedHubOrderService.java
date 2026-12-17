package com.mmx.order.application.service;

import com.mmx.order.application.port.in.AcceptRoutedHubOrderUseCase;
import com.mmx.order.application.port.out.Clock;
import com.mmx.order.application.port.out.CrossOrgMembershipPort;
import com.mmx.order.application.port.out.DelegatedGrantRepository;
import com.mmx.order.application.port.out.InstitutionRepository;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RoutingOutcomeOutbox;
import com.mmx.order.domain.exception.CrossOrgMembershipException;
import com.mmx.order.domain.exception.DuplicateRoutedHubOrderException;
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
 * validation failure rejects, creating no order and emitting no event. Cross-boundary idempotency: a leg-A retry is
 * answered from a read of the already-persisted hub-side order; one that races past that read and collides with the
 * partial unique index is resolved the same way (the caller's transaction is then rollback-only, so the response is
 * not delivered and the client retries into the read).
 *
 * <p>Spec: {@code order-routing} — remote routed order intake at the hub.
 */
public final class AcceptRoutedHubOrderService implements AcceptRoutedHubOrderUseCase {

    private final LegalEntityCode hubLegalEntityCode;
    private final CrossOrgMembershipPort membershipPort;
    private final DelegatedGrantRepository delegatedGrantRepository;
    private final InstitutionRepository institutionRepository;
    private final OrderRepository orderRepository;
    private final RoutingOutcomeOutbox routingOutcomeOutbox;
    private final Clock clock;

    public AcceptRoutedHubOrderService(
            LegalEntityCode hubLegalEntityCode,
            CrossOrgMembershipPort membershipPort,
            DelegatedGrantRepository delegatedGrantRepository,
            InstitutionRepository institutionRepository,
            OrderRepository orderRepository,
            RoutingOutcomeOutbox routingOutcomeOutbox,
            Clock clock) {
        this.hubLegalEntityCode = Objects.requireNonNull(hubLegalEntityCode, "hubLegalEntityCode");
        this.membershipPort = Objects.requireNonNull(membershipPort, "membershipPort");
        this.delegatedGrantRepository = Objects.requireNonNull(delegatedGrantRepository, "delegatedGrantRepository");
        this.institutionRepository = Objects.requireNonNull(institutionRepository, "institutionRepository");
        this.orderRepository = Objects.requireNonNull(orderRepository, "orderRepository");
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

        // A retry of an already-accepted order is answered from a read, before any validation: provoking the
        // unique-index collision would mark the caller's transaction rollback-only (and a later grant change
        // must not turn an order the hub already holds into a rejection).
        if (orderRepository
                .findHubOrderByOriginatingAndRoutingId(provenOriginatingLegalEntityCode, request.routingId())
                .isPresent()) {
            return new RemoteRoutingResponse.Accept(clock.now());
        }

        // Only this hub's own native institutions can be traded on leg A (never another LegalEntity's row).
        Optional<Institution> institution =
                institutionRepository
                        .findByInstitutionCode(request.institutionCode())
                        .filter(i -> !i.isOnboarded() && hubLegalEntityCode.equals(i.getOwningLegalEntityCode()));
        if (institution.isEmpty()) {
            return reject("Unknown institution: " + request.institutionCode());
        }
        Optional<String> refusal =
                OrderAgainstInstitutionPolicy.refusal(institution.get(), request.orderOperation(), request.orderType());
        if (refusal.isPresent()) {
            return reject(refusal.get());
        }
        if (!isPermittedByGrant(request, provenOriginatingLegalEntityCode)) {
            return reject("Delegated grant validation failed for ("
                    + request.institutionCode() + ", " + provenOriginatingLegalEntityCode + ", " + request.currency() + ")");
        }

        MoneyMarketOrder hubOrder =
                MoneyMarketOrder.createHubSideFromRouting(
                        toDraft(request, provenOriginatingLegalEntityCode, institution.get().getDisplayName()),
                        clock.today());
        Instant now = clock.now();
        try {
            MoneyMarketOrder saved = orderRepository.save(hubOrder);
            routingOutcomeOutbox.scheduleAccepted(saved, now);
        } catch (DuplicateRoutedHubOrderException collision) {
            orderRepository
                    .findHubOrderByOriginatingAndRoutingId(provenOriginatingLegalEntityCode, request.routingId())
                    .orElseThrow(() -> collision);
        }
        return new RemoteRoutingResponse.Accept(now);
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

    private static RemoteRoutingResponse reject(String reason) {
        return new RemoteRoutingResponse.Reject(reason);
    }
}
