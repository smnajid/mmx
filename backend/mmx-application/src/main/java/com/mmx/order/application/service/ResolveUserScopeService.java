package com.mmx.order.application.service;

import com.mmx.order.application.port.in.ResolveUserScopeUseCase;
import com.mmx.order.application.port.in.ScopeContext;
import com.mmx.order.application.port.out.ActiveScopeStore;
import com.mmx.order.application.port.out.LegalEntityRepository;
import com.mmx.order.application.port.out.MmxUserRepository;
import com.mmx.order.domain.exception.UnauthorizedUserException;
import com.mmx.order.domain.model.MmxUser;
import com.mmx.order.domain.model.MmxUserId;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.model.UserScope;
import java.util.List;

public final class ResolveUserScopeService implements ResolveUserScopeUseCase {

    private final MmxUserRepository mmxUserRepository;
    private final ActiveScopeStore activeScopeStore;

    private final OrganisationScopes organisationScopes;

    public ResolveUserScopeService(
            MmxUserRepository mmxUserRepository,
            ActiveScopeStore activeScopeStore,
            OrganisationCode deploymentOrganisation,
            LegalEntityRepository legalEntityRepository) {
        this.mmxUserRepository = mmxUserRepository;
        this.activeScopeStore = activeScopeStore;
        this.organisationScopes = new OrganisationScopes(deploymentOrganisation, legalEntityRepository);
    }

    @Override
    public ScopeContext resolve(MmxUserId userId) {
        MmxUser user =
                mmxUserRepository
                        .findById(userId)
                        .orElseThrow(
                                () -> new UnauthorizedUserException("Unknown MMXUser: " + userId.value()));
        List<UserScope> held = organisationScopes.heldBy(user);
        if (held.isEmpty()) {
            throw new UnauthorizedUserException("MMXUser has no allowed scopes: " + userId.value());
        }
        UserScope active =
                activeScopeStore
                        .getActiveScope(userId)
                        .filter(held::contains)
                        .orElseGet(() -> held.get(0));
        activeScopeStore.setActiveScope(userId, active);
        return ScopeContext.from(active);
    }
}
