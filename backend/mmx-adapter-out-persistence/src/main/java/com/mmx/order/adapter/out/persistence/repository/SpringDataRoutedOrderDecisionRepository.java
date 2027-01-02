package com.mmx.order.adapter.out.persistence.repository;

import com.mmx.order.adapter.out.persistence.entity.RoutedOrderDecisionEntity;
import com.mmx.order.adapter.out.persistence.entity.RoutedOrderDecisionId;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.UUID;

public interface SpringDataRoutedOrderDecisionRepository
        extends JpaRepository<RoutedOrderDecisionEntity, RoutedOrderDecisionId> {

    /**
     * Returns 0 when a row already exists for the key. On PostgreSQL the insert waits for an uncommitted row with
     * that key, and raises nothing if it commits, so the calling transaction stays usable.
     */
    @Modifying
    @Query(
            value =
                    """
                    INSERT INTO routed_order_decision
                        (originating_legal_entity_code, routing_id, decision, reason, decided_at)
                    VALUES (:originatingLegalEntityCode, :routingId, :decision, :reason, :decidedAt)
                    ON CONFLICT DO NOTHING
                    """,
            nativeQuery = true)
    int insertIfAbsent(
            @Param("originatingLegalEntityCode") String originatingLegalEntityCode,
            @Param("routingId") UUID routingId,
            @Param("decision") String decision,
            @Param("reason") String reason,
            @Param("decidedAt") Instant decidedAt);
}
