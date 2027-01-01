package com.mmx.order.adapter.out.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.mmx.order.adapter.out.messaging.entity.LegARequestOutboxEntity;
import com.mmx.order.adapter.out.messaging.repository.SpringDataLegARequestOutboxRepository;
import com.mmx.order.application.port.out.LegARequestOutbox;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.domain.model.RoutingId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * JPA-backed {@link LegARequestOutbox}. Every method is {@code Propagation.MANDATORY}: a request is stored
 * in the transaction that commits its order, and a claim holds its row lock until the caller commits it.
 *
 * <p>After the attempt numbered {@code attempts} a request is next due after
 * {@code min(initial * 2^(attempts-1), max)}. There is no attempt limit and no failed state: only
 * {@link #close} ends resending.
 */
public class LegARequestOutboxAdapter implements LegARequestOutbox {

    private static final Logger log = LoggerFactory.getLogger(LegARequestOutboxAdapter.class);

    private final SpringDataLegARequestOutboxRepository repository;
    private final Duration initialBackoff;
    private final Duration maxBackoff;

    public LegARequestOutboxAdapter(
            SpringDataLegARequestOutboxRepository repository, Duration initialBackoff, Duration maxBackoff) {
        if (initialBackoff.toMillis() < 1 || maxBackoff.compareTo(initialBackoff) < 0) {
            throw new IllegalArgumentException(
                    "leg-a backoff needs 1ms <= initial <= max, was initial=" + initialBackoff
                            + " max=" + maxBackoff);
        }
        this.repository = repository;
        this.initialBackoff = initialBackoff;
        this.maxBackoff = maxBackoff;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void schedule(UUID clientOrderId, RemoteRoutingRequest request, Instant now) {
        repository.save(new LegARequestOutboxEntity(
                request.routingId().value(),
                clientOrderId,
                LegARequestPayloadMapper.write(request),
                now,
                now.plus(backoff(1))));
    }

    /**
     * An unreadable request is rescheduled like any other, logged, and passed over, so it never blocks the
     * ones behind it.
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Claim> claimNextDue(Instant now) {
        Optional<LegARequestOutboxEntity> due;
        while ((due = repository.lockNextDue(now)).isPresent()) {
            LegARequestOutboxEntity row = due.get();
            Instant dueAt = row.getNextAttemptAt();
            row.recordAttempt(now, now.plus(backoff(row.getAttempts() + 1)));
            // Flushed now: the next lockNextDue of this transaction must see the new due time.
            repository.saveAndFlush(row);
            try {
                return Optional.of(new Claim(
                        row.getClientOrderId(),
                        LegARequestPayloadMapper.read(row.getPayload()),
                        row.getAttempts(),
                        dueAt));
            } catch (JsonProcessingException | RuntimeException ex) {
                // The exception itself is not logged: its message can quote the payload.
                log.error(
                        "Stored leg-A request cannot be read, routingId={} attempt={} cause={}; it stays pending",
                        row.getRoutingId(),
                        row.getAttempts(),
                        ex.getClass().getSimpleName());
            }
        }
        return Optional.empty();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(Claim claim) {
        repository.lockByRoutingId(claim.request().routingId().value()).ifPresent(row -> {
            row.handBack(claim.attempt(), claim.dueAt());
            repository.save(row);
        });
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void close(RoutingId routingId) {
        repository.findById(routingId.value()).ifPresent(row -> {
            row.close();
            repository.save(row);
        });
    }

    /** {@code min(initial * 2^(attempts-1), max)}, computed without overflow for any attempt count. */
    private Duration backoff(int attempts) {
        Duration delay = initialBackoff;
        for (int i = 1; i < attempts && delay.compareTo(maxBackoff) < 0; i++) {
            delay = delay.multipliedBy(2);
        }
        return delay.compareTo(maxBackoff) < 0 ? delay : maxBackoff;
    }
}
