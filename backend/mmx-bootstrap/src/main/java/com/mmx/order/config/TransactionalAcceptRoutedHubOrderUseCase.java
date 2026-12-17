package com.mmx.order.config;

import com.mmx.order.application.port.in.AcceptRoutedHubOrderUseCase;
import com.mmx.order.application.port.out.RemoteRoutingRequest;
import com.mmx.order.application.port.out.RemoteRoutingResponse;
import com.mmx.order.domain.model.LegalEntityCode;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transaction boundary for the hub's leg-A accept: the hub-side order and its leg-B {@code ACCEPTED} outbox row
 * (a {@code MANDATORY} write) commit or roll back together. Registered by
 * {@link CrossOrgRoutingModuleConfiguration} only on a hub deployment.
 */
public class TransactionalAcceptRoutedHubOrderUseCase implements AcceptRoutedHubOrderUseCase {

    private final AcceptRoutedHubOrderUseCase delegate;

    public TransactionalAcceptRoutedHubOrderUseCase(AcceptRoutedHubOrderUseCase delegate) {
        this.delegate = delegate;
    }

    @Override
    @Transactional
    public RemoteRoutingResponse accept(
            RemoteRoutingRequest request, LegalEntityCode provenOriginatingLegalEntityCode) {
        return delegate.accept(request, provenOriginatingLegalEntityCode);
    }
}
