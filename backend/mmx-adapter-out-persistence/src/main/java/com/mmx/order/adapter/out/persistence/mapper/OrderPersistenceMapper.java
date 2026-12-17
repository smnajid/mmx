package com.mmx.order.adapter.out.persistence.mapper;

import org.springframework.stereotype.Component;

import com.mmx.order.adapter.out.persistence.entity.OrderEntity;
import com.mmx.order.domain.model.Assignment;
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.DealingReference;
import com.mmx.order.domain.model.ExecutionDetails;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.HandoffStatus;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MoneyMarketOrder;
import com.mmx.order.domain.model.NoticePeriod;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderStatus;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RejectionOrigin;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;
import com.mmx.order.domain.model.TraderId;

@Component
public class OrderPersistenceMapper {

    public OrderEntity toEntity(MoneyMarketOrder order) {
        OrderEntity e = new OrderEntity();
        e.setId(order.getId());
        e.setExternalOrderReference(order.getExternalOrderReference().value());
        e.setLegalEntityCode(order.getLegalEntityCode().value());
        e.setOrderType(order.getOrderType().name());
        e.setOrderOperation(order.getOrderOperation().name());
        e.setPortfolioNumber(order.getPortfolioNumber().value());
        e.setCurrency(order.getCurrency());
        e.setAmount(order.getAmount());
        e.setValueDate(order.getValueDate());
        e.setMinimumRate(order.getMinimumRate());
        e.setTenor(order.getTenor() != null ? order.getTenor().name() : null);
        e.setNoticePeriod(order.getNoticePeriod() != null ? order.getNoticePeriod().name() : null);
        e.setSourceContractNumber(
                order.getSourceContractNumber() != null ? order.getSourceContractNumber().value() : null);
        e.setInstitutionCode(order.getInstitutionCode());
        e.setCounterparty(order.getCounterparty());
        e.setStatus(order.getStatus().name());
        e.setCreatedAt(order.getCreatedAt());
        e.setUpdatedAt(order.getUpdatedAt());
        e.setRejectionReason(order.getRejectionReason());
        e.setRejectionOrigin(order.getRejectionOrigin() != null ? order.getRejectionOrigin().name() : null);
        e.setHandoffStatus(order.getHandoffStatus() != null ? order.getHandoffStatus().name() : null);
        if (order.getRoutingId() != null) {
            e.setRoutingId(order.getRoutingId().value());
        }
        if (order.getOriginatingLegalEntityCode() != null) {
            e.setOriginatingLegalEntityCode(order.getOriginatingLegalEntityCode().value());
        }
        if (order.getOriginatingExternalOrderReference() != null) {
            e.setOriginatingExternalOrderReference(order.getOriginatingExternalOrderReference().value());
        }
        e.setCounterpartyAccount(order.getCounterpartyAccount());
        e.setClientCounterpartyAccount(order.getClientCounterpartyAccount());

        if (order.getAssignment() != null) {
            e.setAssignedTraderId(order.getAssignment().traderId().value());
            e.setAssignedAt(order.getAssignment().assignedAt());
        }

        if (order.getExecutionDetails() != null) {
            ExecutionDetails ex = order.getExecutionDetails();
            e.setExecutedRate(ex.executedRate());
            e.setCounterparty(ex.counterparty());
            e.setInstitutionCode(ex.institutionCode());
            e.setExecutionTime(ex.executionTime());
            e.setDealingReference(ex.dealingReference().value());
            e.setGeneratedContractNumber(ex.generatedContractNumber().value());
        }

        return e;
    }

    public MoneyMarketOrder toDomain(OrderEntity e) {
        Tenor tenor = e.getTenor() != null ? Tenor.valueOf(e.getTenor()) : null;
        NoticePeriod noticePeriod = e.getNoticePeriod() != null ? NoticePeriod.valueOf(e.getNoticePeriod()) : null;
        ContractNumber sourceContract = e.getSourceContractNumber() != null
                ? new ContractNumber(e.getSourceContractNumber()) : null;

        HandoffStatus handoff =
                e.getHandoffStatus() != null ? HandoffStatus.valueOf(e.getHandoffStatus()) : null;
        RoutingId routingId = e.getRoutingId() != null ? new RoutingId(e.getRoutingId()) : null;
        LegalEntityCode originatingLegalEntity =
                e.getOriginatingLegalEntityCode() != null
                        ? new LegalEntityCode(e.getOriginatingLegalEntityCode())
                        : null;
        ExternalOrderReference originatingExternalRef =
                e.getOriginatingExternalOrderReference() != null
                        ? new ExternalOrderReference(e.getOriginatingExternalOrderReference())
                        : null;

        MoneyMarketOrder order = MoneyMarketOrder.reconstitute(
                e.getId(),
                new ExternalOrderReference(e.getExternalOrderReference()),
                legalEntityCodeFromEntity(e),
                OrderType.valueOf(e.getOrderType()),
                OrderOperation.valueOf(e.getOrderOperation()),
                new PortfolioNumber(e.getPortfolioNumber()),
                e.getCurrency(),
                e.getAmount(),
                e.getValueDate(),
                e.getMinimumRate(),
                tenor,
                noticePeriod,
                sourceContract,
                e.getInstitutionCode(),
                e.getCounterparty(),
                OrderStatus.valueOf(e.getStatus()),
                buildAssignment(e),
                buildExecutionDetails(e),
                e.getRejectionReason(),
                e.getRejectionOrigin() != null ? RejectionOrigin.valueOf(e.getRejectionOrigin()) : null,
                handoff,
                routingId,
                originatingLegalEntity,
                originatingExternalRef,
                e.getCreatedAt(),
                e.getUpdatedAt());
        order.restoreCounterpartyAccounts(e.getCounterpartyAccount(), e.getClientCounterpartyAccount());
        return order;
    }

    private static LegalEntityCode legalEntityCodeFromEntity(OrderEntity e) {
        String code = e.getLegalEntityCode();
        return code != null ? new LegalEntityCode(code) : new LegalEntityCode("LOC");
    }

    private Assignment buildAssignment(OrderEntity e) {
        if (e.getAssignedTraderId() == null) return null;
        return new Assignment(new TraderId(e.getAssignedTraderId()), e.getAssignedAt());
    }

    private ExecutionDetails buildExecutionDetails(OrderEntity e) {
        if (e.getExecutedRate() == null) return null;
        DealingReference dealRef = e.getDealingReference() != null
                ? new DealingReference(e.getDealingReference()) : null;
        ContractNumber contractNum = e.getGeneratedContractNumber() != null
                ? new ContractNumber(e.getGeneratedContractNumber()) : null;
        String institutionCode = e.getInstitutionCode() != null ? e.getInstitutionCode() : "LEGACY";
        return new ExecutionDetails(
                e.getExecutedRate(), e.getCounterparty(), institutionCode,
                e.getExecutionTime(), dealRef, contractNum);
    }
}
