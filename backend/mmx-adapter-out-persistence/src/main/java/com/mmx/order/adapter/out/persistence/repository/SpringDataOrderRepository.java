package com.mmx.order.adapter.out.persistence.repository;

import com.mmx.order.adapter.out.persistence.entity.OrderEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface SpringDataOrderRepository extends JpaRepository<OrderEntity, UUID> {

    /** {@code SELECT ... FOR UPDATE}: the row stays locked until the calling transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OrderEntity o WHERE o.id = :id")
    Optional<OrderEntity> findByIdForUpdate(@Param("id") UUID id);

    /** As {@link #findByIdForUpdate}, for the client-side order (no originating LegalEntity) of a routed pair. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OrderEntity o WHERE o.routingId = :routingId AND o.originatingLegalEntityCode IS NULL")
    Optional<OrderEntity> findClientOrderByRoutingIdForUpdate(@Param("routingId") UUID routingId);

    Optional<OrderEntity> findByExternalOrderReference(String externalOrderReference);

    Optional<OrderEntity> findByLegalEntityCodeAndExternalOrderReference(
            String legalEntityCode, String externalOrderReference);

    Optional<OrderEntity> findByRoutingIdAndOriginatingLegalEntityCodeIsNull(UUID routingId);

    Optional<OrderEntity> findByRoutingIdAndOriginatingLegalEntityCodeIsNotNull(UUID routingId);

    Optional<OrderEntity> findByRoutingIdAndOriginatingLegalEntityCode(
            UUID routingId, String originatingLegalEntityCode);

    List<OrderEntity> findByLegalEntityCodeAndStatusAndOrderType(
            String legalEntityCode, String status, String orderType);

    Page<OrderEntity> findByLegalEntityCodeAndStatusAndOrderTypeOrderByValueDateAsc(
            String legalEntityCode, String status, String orderType, Pageable pageable);

    Page<OrderEntity> findByLegalEntityCodeAndStatusAndOrderTypeAndValueDateBetweenOrderByValueDateAsc(
            String legalEntityCode,
            String status,
            String orderType,
            LocalDate valueDateStartInclusive,
            LocalDate valueDateEndInclusive,
            Pageable pageable);

    Page<OrderEntity> findByLegalEntityCodeAndOrderType(String legalEntityCode, String orderType, Pageable pageable);

    Page<OrderEntity> findByLegalEntityCodeAndOrderTypeAndStatusIn(
            String legalEntityCode, String orderType, Collection<String> statuses, Pageable pageable);

    List<OrderEntity> findByLegalEntityCodeAndAssignedTraderIdAndStatus(
            String legalEntityCode, String assignedTraderId, String status);

    Optional<OrderEntity> findByGeneratedContractNumberAndOrderTypeAndOrderOperationAndStatus(
            String generatedContractNumber,
            String orderType,
            String orderOperation,
            String status);

    List<OrderEntity> findByPortfolioNumberAndOrderTypeAndOrderOperationAndStatusOrderByValueDateAsc(
            String portfolioNumber,
            String orderType,
            String orderOperation,
            String status);

    @Query(
            """
            SELECT DISTINCT o.sourceContractNumber
            FROM OrderEntity o
            WHERE o.sourceContractNumber IN :contractNumbers
              AND o.orderOperation = :orderOperation
              AND o.status <> :cancelledStatus
            """)
    Set<String> findRedeemedContractNumbers(
            @Param("contractNumbers") List<String> contractNumbers,
            @Param("orderOperation") String orderOperation,
            @Param("cancelledStatus") String cancelledStatus);
}
