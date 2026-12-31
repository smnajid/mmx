package com.mmx.order.adapter.out.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.domain.model.ContractNumber;
import com.mmx.order.domain.model.ExternalOrderReference;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.NoticePeriod;
import com.mmx.order.domain.model.OrderOperation;
import com.mmx.order.domain.model.OrderType;
import com.mmx.order.domain.model.PortfolioNumber;
import com.mmx.order.domain.model.RoutingId;
import com.mmx.order.domain.model.Tenor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * The JSON form in which a leg-A request is stored until it is answered. It never leaves the deployment and
 * is not the wire format. Decimals are kept as strings, so value and scale come back exactly.
 */
final class LegARequestPayloadMapper {

    private static final ObjectMapper JSON = new ObjectMapper();

    private LegARequestPayloadMapper() {}

    static String write(RemoteRoutingRequest request) {
        var stored = new StoredRequest(
                request.originatingLegalEntityCode().value(),
                request.routingId().value(),
                request.portfolioNumber().value(),
                request.institutionCode(),
                request.originatingExternalOrderReference().value(),
                request.currency(),
                request.amount().toString(),
                request.valueDate().toString(),
                request.orderType().name(),
                request.orderOperation().name(),
                request.tenor() != null ? request.tenor().name() : null,
                request.noticePeriod() != null ? request.noticePeriod().name() : null,
                request.minimumRate() != null ? request.minimumRate().toString() : null,
                request.sourceContractNumber() != null ? request.sourceContractNumber().value() : null,
                request.clientCounterpartyAccount());
        try {
            return JSON.writeValueAsString(stored);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize the leg-A request " + request.routingId(), ex);
        }
    }

    /** Failures may quote the payload in their message; callers must not log them. */
    static RemoteRoutingRequest read(String payload) throws JsonProcessingException {
        StoredRequest stored = JSON.readValue(payload, StoredRequest.class);
        return new RemoteRoutingRequest(
                new LegalEntityCode(stored.originatingLegalEntityCode()),
                new RoutingId(stored.routingId()),
                new PortfolioNumber(stored.portfolioNumber()),
                stored.institutionCode(),
                new ExternalOrderReference(stored.originatingExternalOrderReference()),
                stored.currency(),
                new BigDecimal(stored.amount()),
                LocalDate.parse(stored.valueDate()),
                OrderType.valueOf(stored.orderType()),
                OrderOperation.valueOf(stored.orderOperation()),
                stored.tenor() != null ? Tenor.valueOf(stored.tenor()) : null,
                stored.noticePeriod() != null ? NoticePeriod.valueOf(stored.noticePeriod()) : null,
                stored.minimumRate() != null ? new BigDecimal(stored.minimumRate()) : null,
                stored.sourceContractNumber() != null ? new ContractNumber(stored.sourceContractNumber()) : null,
                stored.clientCounterpartyAccount());
    }

    private record StoredRequest(
            String originatingLegalEntityCode,
            UUID routingId,
            String portfolioNumber,
            String institutionCode,
            String originatingExternalOrderReference,
            String currency,
            String amount,
            String valueDate,
            String orderType,
            String orderOperation,
            String tenor,
            String noticePeriod,
            String minimumRate,
            String sourceContractNumber,
            String clientCounterpartyAccount) {}
}
