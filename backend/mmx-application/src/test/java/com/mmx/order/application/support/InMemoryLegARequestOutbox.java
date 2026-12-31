package com.mmx.order.application.support;

import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.domain.model.RoutingId;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** In-memory {@link LegARequestOutbox} with a flat one minute backoff after a claim. */
public final class InMemoryLegARequestOutbox implements LegARequestOutbox {

    private static final Duration INITIAL_BACKOFF = Duration.ofSeconds(15);
    private static final Duration CLAIM_BACKOFF = Duration.ofMinutes(1);

    public record Row(
            UUID clientOrderId, RemoteRoutingRequest request, boolean open, int attempts, Instant nextAttemptAt) {}

    private final InMemoryUnitOfWork unitOfWork;
    private Map<RoutingId, Row> rows = new LinkedHashMap<>();

    public InMemoryLegARequestOutbox(InMemoryUnitOfWork unitOfWork) {
        this.unitOfWork = unitOfWork;
        unitOfWork.enlist(() -> {
            Map<RoutingId, Row> before = new LinkedHashMap<>(rows);
            return () -> rows = before;
        });
    }

    @Override
    public void schedule(UUID clientOrderId, RemoteRoutingRequest request, Instant now) {
        requireUnitOfWork();
        rows.put(request.routingId(), new Row(clientOrderId, request, true, 1, now.plus(INITIAL_BACKOFF)));
    }

    @Override
    public Optional<Claim> claimNextDue(Instant now) {
        requireUnitOfWork();
        return rows.values().stream()
                .filter(r -> r.open() && !r.nextAttemptAt().isAfter(now))
                .min(Comparator.comparing(Row::nextAttemptAt))
                .map(r -> {
                    rows.put(
                            r.request().routingId(),
                            new Row(r.clientOrderId(), r.request(), true, r.attempts() + 1, now.plus(CLAIM_BACKOFF)));
                    return new Claim(r.clientOrderId(), r.request(), r.attempts() + 1, r.nextAttemptAt());
                });
    }

    @Override
    public void release(Claim claim) {
        requireUnitOfWork();
        RoutingId routingId = claim.request().routingId();
        Row row = rows.get(routingId);
        if (row != null && row.open() && row.attempts() == claim.attempt()) {
            rows.put(
                    routingId,
                    new Row(row.clientOrderId(), row.request(), true, claim.attempt() - 1, claim.dueAt()));
        }
    }

    @Override
    public void close(RoutingId routingId) {
        requireUnitOfWork();
        Row row = rows.get(routingId);
        if (row != null) {
            rows.put(routingId, new Row(row.clientOrderId(), row.request(), false, row.attempts(), row.nextAttemptAt()));
        }
    }

    public Map<RoutingId, Row> rows() {
        return rows;
    }

    public Row row(RoutingId routingId) {
        return rows.get(routingId);
    }

    private void requireUnitOfWork() {
        if (!unitOfWork.isActive()) {
            throw new IllegalStateException("the outbox needs a unit of work");
        }
    }
}
