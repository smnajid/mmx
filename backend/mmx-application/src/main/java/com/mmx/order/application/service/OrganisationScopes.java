package com.mmx.order.application.service;

import com.mmx.order.application.port.out.LegalEntityRepository;
import com.mmx.order.domain.model.MmxUser;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.model.UserScope;

import java.util.Comparator;
import java.util.List;

/** Filters a user's scopes down to those whose LegalEntity belongs to this deployment's Organisation. */
final class OrganisationScopes {

    private static final Comparator<UserScope> ORDER =
            Comparator.comparing((UserScope s) -> s.legalEntityCode().value()).thenComparing(UserScope::role);

    private final OrganisationCode deploymentOrganisation;
    private final LegalEntityRepository legalEntityRepository;

    OrganisationScopes(OrganisationCode deploymentOrganisation, LegalEntityRepository legalEntityRepository) {
        this.deploymentOrganisation = deploymentOrganisation;
        this.legalEntityRepository = legalEntityRepository;
    }

    /** In-Organisation scopes ordered by (legalEntityCode, role). */
    List<UserScope> heldBy(MmxUser user) {
        return user.getScopes().stream().filter(this::isInOrganisation).sorted(ORDER).toList();
    }

    boolean isInOrganisation(UserScope scope) {
        return legalEntityRepository.belongsToOrganisation(scope.legalEntityCode(), deploymentOrganisation);
    }
}
