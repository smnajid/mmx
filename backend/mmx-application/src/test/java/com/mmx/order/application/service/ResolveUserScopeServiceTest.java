package com.mmx.order.application.service;

import com.mmx.order.application.port.in.ScopeContext;
import com.mmx.order.application.port.out.ActiveScopeStore;
import com.mmx.order.application.support.InMemoryActiveScopeStore;
import com.mmx.order.application.support.InMemoryLegalEntityRepository;
import com.mmx.order.application.support.InMemoryMmxUserRepository;
import com.mmx.order.domain.exception.UnauthorizedUserException;
import com.mmx.order.domain.model.LegalEntity;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MmxUser;
import com.mmx.order.domain.model.MmxUserId;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.model.Role;
import com.mmx.order.domain.model.UserScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("fast")
class ResolveUserScopeServiceTest {

    static final OrganisationCode LODH = new OrganisationCode("LODH");
    static final OrganisationCode CGEG = new OrganisationCode("CGEG");
    static final LegalEntityCode LOC = new LegalEntityCode("LOC");
    static final LegalEntityCode PAR = new LegalEntityCode("PAR");
    static final LegalEntityCode CGD = new LegalEntityCode("CGD");
    static final UserScope LOC_TRADER = new UserScope(LOC, Role.TRADER);
    static final UserScope PAR_CLIENT = new UserScope(PAR, Role.CLIENT_REPRESENTATIVE);
    static final UserScope CGD_CLIENT = new UserScope(CGD, Role.CLIENT_REPRESENTATIVE);
    static final MmxUserId USER = new MmxUserId("demo-trader");

    InMemoryLegalEntityRepository legalEntities;
    InMemoryMmxUserRepository users;
    ActiveScopeStore activeScopeStore;

    @BeforeEach
    void setUp() {
        LegalEntity loc = LegalEntity.tradingHub(LOC, LODH);
        legalEntities =
                new InMemoryLegalEntityRepository()
                        .put(loc)
                        .put(LegalEntity.tradingClient(PAR, LODH, loc))
                        .put(LegalEntity.tradingClient(CGD, CGEG, loc));
        users = new InMemoryMmxUserRepository();
        activeScopeStore = new InMemoryActiveScopeStore();
    }

    ResolveUserScopeService on(OrganisationCode org) {
        return new ResolveUserScopeService(users, activeScopeStore, org, legalEntities);
    }

    @Test
    void default_isFirstInOrganisationScope_notAForeignOne() {
        users.put(MmxUser.create(USER, Set.of(CGD_CLIENT, LOC_TRADER, PAR_CLIENT)));

        assertThat(on(LODH).resolve(USER)).isEqualTo(ScopeContext.from(LOC_TRADER));
        activeScopeStore.setActiveScope(USER, null);
        assertThat(on(CGEG).resolve(USER)).isEqualTo(ScopeContext.from(CGD_CLIENT));
    }

    @Test
    void userWithOnlyForeignScopes_isUnauthorised() {
        users.put(MmxUser.create(USER, Set.of(LOC_TRADER, PAR_CLIENT)));

        assertThatThrownBy(() -> on(CGEG).resolve(USER)).isInstanceOf(UnauthorizedUserException.class);
    }

    @Test
    void storedForeignActiveScope_isIgnoredAndReplacedByDefault() {
        users.put(MmxUser.create(USER, Set.of(CGD_CLIENT, LOC_TRADER)));
        activeScopeStore.setActiveScope(USER, LOC_TRADER);

        assertThat(on(CGEG).resolve(USER)).isEqualTo(ScopeContext.from(CGD_CLIENT));
    }
}
