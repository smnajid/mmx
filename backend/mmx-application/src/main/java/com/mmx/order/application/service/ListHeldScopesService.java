package com.mmx.order.application.service;

import com.mmx.order.application.port.in.HeldScopes;
import com.mmx.order.application.port.in.ListHeldScopesUseCase;
import com.mmx.order.application.port.in.ResolveUserScopeUseCase;
import com.mmx.order.application.port.out.LegalEntityRepository;
import com.mmx.order.application.port.out.MmxUserRepository;
import com.mmx.order.domain.exception.UnauthorizedUserException;
import com.mmx.order.domain.model.MmxUser;
import com.mmx.order.domain.model.MmxUserId;
import com.mmx.order.domain.model.OrganisationCode;

public final class ListHeldScopesService implements ListHeldScopesUseCase {

    private final MmxUserRepository mmxUserRepository;
    private final OrganisationScopes organisationScopes;
    private final ResolveUserScopeUseCase resolveUserScopeUseCase;

    public ListHeldScopesService(
            MmxUserRepository mmxUserRepository,
            OrganisationCode deploymentOrganisation,
            LegalEntityRepository legalEntityRepository,
            ResolveUserScopeUseCase resolveUserScopeUseCase) {
        this.mmxUserRepository = mmxUserRepository;
        this.organisationScopes = new OrganisationScopes(deploymentOrganisation, legalEntityRepository);
        this.resolveUserScopeUseCase = resolveUserScopeUseCase;
    }

    @Override
    public HeldScopes list(MmxUserId userId) {
        MmxUser user =
                mmxUserRepository
                        .findById(userId)
                        .orElseThrow(() -> new UnauthorizedUserException("Unknown MMXUser: " + userId.value()));
        return new HeldScopes(organisationScopes.heldBy(user), resolveUserScopeUseCase.resolve(userId));
    }
}
