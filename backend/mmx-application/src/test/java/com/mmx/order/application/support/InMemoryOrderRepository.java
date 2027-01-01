package com.mmx.order.application.support;

import com.mmx.order.application.port.in.OrderPage;
import com.mmx.order.application.port.out.ExecutedSubscriptionContract;
import com.mmx.order.application.port.out.ExecutedSubscriptionContractInfo;
import com.mmx.order.application.port.out.OrderRepository;
import com.mmx.order.domain.exception.DuplicateClientOrderException;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.TraderId;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * In-memory client-side order store. It keeps and hands out copies, so a change that was not saved is not
 * visible to the next read, as with a database.
 */
public final class InMemoryOrderRepository implements OrderRepository {

    private final InMemoryUnitOfWork unitOfWork;
    private Map<UUID, MoneyMarketOrder> orders = new LinkedHashMap<>();
    private final List<UUID> lockedReads = new ArrayList<>();
    private final Map<String, ExecutedSubscriptionContractInfo> executedSubscriptions = new LinkedHashMap<>();

    public InMemoryOrderRepository(InMemoryUnitOfWork unitOfWork) {
        this.unitOfWork = unitOfWork;
        unitOfWork.enlist(() -> {
            Map<UUID, MoneyMarketOrder> before = new LinkedHashMap<>(orders);
            return () -> orders = before;
        });
    }

    public void putExecutedSubscription(String contractNumber, ExecutedSubscriptionContractInfo info) {
        executedSubscriptions.put(contractNumber, info);
    }

    public List<MoneyMarketOrder> all() {
        return orders.values().stream().map(InMemoryOrderRepository::copy).toList();
    }

    public MoneyMarketOrder only() {
        if (orders.size() != 1) {
            throw new AssertionError("expected exactly one stored order, found " + orders.size());
        }
        return all().getFirst();
    }

    public void remove(UUID id) {
        orders.remove(id);
    }

    /** Ids read under a lock, in order. */
    public List<UUID> lockedReads() {
        return lockedReads;
    }

    @Override
    public MoneyMarketOrder save(MoneyMarketOrder order) {
        orders.put(order.getId(), copy(order));
        return copy(order);
    }

    @Override
    public MoneyMarketOrder saveNewClientOrder(MoneyMarketOrder order) {
        if (findByLegalEntityAndExternalReference(order.getLegalEntityCode(), order.getExternalOrderReference())
                .isPresent()) {
            throw new DuplicateClientOrderException("duplicate " + order.getExternalOrderReference().value(), null);
        }
        return save(order);
    }

    @Override
    public Optional<MoneyMarketOrder> findById(UUID id) {
        return Optional.ofNullable(orders.get(id)).map(InMemoryOrderRepository::copy);
    }

    @Override
    public Optional<MoneyMarketOrder> findByIdForUpdate(UUID id) {
        if (!unitOfWork.isActive()) {
            throw new IllegalStateException("a locked read needs a unit of work");
        }
        lockedReads.add(id);
        return findById(id);
    }

    @Override
    public Optional<MoneyMarketOrder> findByLegalEntityAndExternalReference(
            LegalEntityCode legalEntityCode, ExternalOrderReference reference) {
        return orders.values().stream()
                .filter(o -> o.getLegalEntityCode().equals(legalEntityCode)
                        && o.getExternalOrderReference().equals(reference))
                .findFirst()
                .map(InMemoryOrderRepository::copy);
    }

    @Override
    public Optional<MoneyMarketOrder> findRoutedClientOrderByRoutingIdForUpdate(RoutingId routingId) {
        return orders.values().stream()
                .filter(o -> routingId.equals(o.getRoutingId()) && o.getOriginatingLegalEntityCode() == null)
                .findFirst()
                .flatMap(o -> findByIdForUpdate(o.getId()));
    }

    private static MoneyMarketOrder copy(MoneyMarketOrder o) {
        return MoneyMarketOrder.reconstitute(
                o.getId(),
                o.getExternalOrderReference(),
                o.getLegalEntityCode(),
                o.getOrderType(),
                o.getOrderOperation(),
                o.getPortfolioNumber(),
                o.getCurrency(),
                o.getAmount(),
                o.getValueDate(),
                o.getMinimumRate(),
                o.getTenor(),
                o.getNoticePeriod(),
                o.getSourceContractNumber(),
                o.getInstitutionCode(),
                o.getCounterparty(),
                o.getStatus(),
                o.getAssignment(),
                o.getExecutionDetails(),
                o.getRejectionReason(),
                o.getRejectionOrigin(),
                o.getHandoffStatus(),
                o.getRoutingId(),
                o.getOriginatingLegalEntityCode(),
                o.getOriginatingExternalOrderReference(),
                o.getCreatedAt(),
                o.getUpdatedAt());
    }

    @Override
    public Optional<MoneyMarketOrder> findByExternalOrderReference(ExternalOrderReference reference) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Optional<MoneyMarketOrder> findRoutedClientOrderByRoutingId(RoutingId routingId) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Optional<MoneyMarketOrder> findHubOrderByRoutingId(RoutingId routingId) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Optional<MoneyMarketOrder> findHubOrderByOriginatingAndRoutingId(
            LegalEntityCode originatingLegalEntityCode, RoutingId routingId) {
        throw new UnsupportedOperationException();
    }

    @Override
    public List<MoneyMarketOrder> findByStatusAndOrderType(
            LegalEntityCode legalEntityCode, OrderStatus status, OrderType orderType) {
        throw new UnsupportedOperationException();
    }

    @Override
    public OrderPage findReceivedPageByOrderType(
            LegalEntityCode legalEntityCode,
            OrderType orderType,
            Optional<LocalDate> valueDateFrom,
            Optional<LocalDate> valueDateTo,
            int page,
            int size) {
        throw new UnsupportedOperationException();
    }

    @Override
    public OrderPage findClientOrders(
            LegalEntityCode legalEntityCode, OrderType orderType, Set<OrderStatus> statuses, int page, int size) {
        throw new UnsupportedOperationException();
    }

    @Override
    public List<MoneyMarketOrder> findByAssignedTraderIdAndStatus(
            LegalEntityCode legalEntityCode, TraderId traderId, OrderStatus status) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Optional<ExecutedSubscriptionContractInfo> findExecutedSubscriptionByContractNumber(
            String contractNumber) {
        return Optional.ofNullable(executedSubscriptions.get(contractNumber));
    }

    @Override
    public List<ExecutedSubscriptionContract> findExecutedSubscriptionsByPortfolioAndOrderType(
            String portfolioNumber, OrderType orderType) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Set<String> findContractNumbersWithNonCancelledRedemption(List<String> contractNumbers) {
        throw new UnsupportedOperationException();
    }
}
