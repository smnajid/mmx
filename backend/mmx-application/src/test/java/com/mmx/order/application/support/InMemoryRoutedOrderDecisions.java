package com.mmx.order.application.support;

import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.application.port.out.RoutedOrderDecisions;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.RoutingId;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class InMemoryRoutedOrderDecisions implements RoutedOrderDecisions {

    private record Key(LegalEntityCode originatingLegalEntityCode, RoutingId routingId) {}

    private final Map<Key, RemoteRoutingResponse> decisions = new LinkedHashMap<>();

    @Override
    public Optional<RemoteRoutingResponse> recordUnlessDecided(
            LegalEntityCode originatingLegalEntityCode,
            RoutingId routingId,
            RemoteRoutingResponse decision,
            Instant decidedAt) {
        return Optional.ofNullable(
                decisions.putIfAbsent(new Key(originatingLegalEntityCode, routingId), decision));
    }

    /** The standing decisions, in the order they were recorded. */
    public List<RemoteRoutingResponse> recorded() {
        return List.copyOf(decisions.values());
    }
}
