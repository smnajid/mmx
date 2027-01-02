package com.mmx.order.adapter.out.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.util.Objects;
import java.util.UUID;

@Embeddable
public class RoutedOrderDecisionId implements Serializable {

    @Column(name = "originating_legal_entity_code", nullable = false, length = 3)
    private String originatingLegalEntityCode;

    @Column(name = "routing_id", nullable = false)
    private UUID routingId;

    protected RoutedOrderDecisionId() {}

    public RoutedOrderDecisionId(String originatingLegalEntityCode, UUID routingId) {
        this.originatingLegalEntityCode = originatingLegalEntityCode;
        this.routingId = routingId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof RoutedOrderDecisionId that)) {
            return false;
        }
        return Objects.equals(originatingLegalEntityCode, that.originatingLegalEntityCode)
                && Objects.equals(routingId, that.routingId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(originatingLegalEntityCode, routingId);
    }
}
