package com.mmx.order.application.service;

import com.mmx.order.application.port.in.HeldScopes;
import com.mmx.order.application.port.in.ScopeContext;
import com.mmx.order.application.support.InMemoryActiveScopeStore;
import com.mmx.order.application.support.InMemoryLegalEntityRepository;
import com.mmx.order.application.support.InMemoryMmxUserRepository;
import com.mmx.order.domain.exception.UnauthorizedUserException;
import com.mmx.order.domain.model.LegalEntity;
import com.mmx.order.domain.model.MmxUser;
import com.mmx.order.domain.model.MmxUserId;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.model.UserScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static com.mmx.order.application.service.ResolveUserScopeServiceTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("fast")
class ListHeldScopesServiceTest {

    InMemoryLegalEntityRepository legalEntities;
    InMemoryMmxUserRepository users;

    @BeforeEach
    void setUp() {
        LegalEntity loc = LegalEntity.tradingHub(LOC, LODH);
        legalEntities =
                new InMemoryLegalEntityRepository()
                        .put(loc)
                        .put(LegalEntity.tradingClient(PAR, LODH, loc))
                        .put(LegalEntity.tradingClient(CGD, CGEG, loc));
        users = new InMemoryMmxUserRepository();
        users.put(MmxUser.create(USER, Set.of(PAR_CLIENT, CGD_CLIENT, LOC_TRADER)));
    }

    ListHeldScopesService on(OrganisationCode org) {
        ResolveUserScopeService resolve =
                new ResolveUserScopeService(
                        users, new InMemoryActiveScopeStore(), org, legalEntities);
        return new ListHeldScopesService(users, org, legalEntities, resolve);
    }

    @Test
    void clientDeployment_listsOnlyOwnOrganisationScopes() {
        HeldScopes result = on(CGEG).list(USER);

        assertThat(result.heldScopes()).containsExactly(CGD_CLIENT);
        assertThat(result.activeScope()).isEqualTo(ScopeContext.from(CGD_CLIENT));
    }

    @Test
    void hubDeployment_listsLocAndParInOrder() {
        HeldScopes result = on(LODH).list(USER);

        assertThat(result.heldScopes()).containsExactly(LOC_TRADER, PAR_CLIENT);
        assertThat(result.activeScope()).isEqualTo(ScopeContext.from(LOC_TRADER));
    }

    @Test
    void unknownUser_isUnauthorised() {
        assertThatThrownBy(() -> on(LODH).list(new MmxUserId("nobody")))
                .isInstanceOf(UnauthorizedUserException.class);
    }
}
