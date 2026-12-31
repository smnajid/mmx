package com.mmx.order.adapter.out.messaging.repository;

import com.mmx.order.adapter.out.messaging.entity.LegARequestOutboxEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface SpringDataLegARequestOutboxRepository extends JpaRepository<LegARequestOutboxEntity, UUID> {

    /**
     * Locks the open request that has been due the longest, until the transaction ends. A row another
     * transaction holds is skipped, not waited for, so two instances never claim the same request.
     */
    @Query(value = """
            SELECT * FROM leg_a_request_outbox
            WHERE status = 'PENDING' AND next_attempt_at <= :now
            ORDER BY next_attempt_at
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<LegARequestOutboxEntity> lockNextDue(@Param("now") Instant now);

    /** Locks one request until the transaction ends, waiting for whoever holds it. */
    @Query(value = "SELECT * FROM leg_a_request_outbox WHERE routing_id = :routingId FOR UPDATE",
            nativeQuery = true)
    Optional<LegARequestOutboxEntity> lockByRoutingId(@Param("routingId") UUID routingId);
}
