package com.mmx.order.application.support;

import com.mmx.order.application.port.out.LegalEntityRepository;
import com.mmx.order.domain.model.LegalEntity;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.model.TradingClientRole;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** In-memory {@link LegalEntityRepository} for application tests. Unregistered codes are treated as members of any Organisation. */
public final class InMemoryLegalEntityRepository implements LegalEntityRepository {

    private final Map<LegalEntityCode, LegalEntity> store = new LinkedHashMap<>();

    public InMemoryLegalEntityRepository put(LegalEntity entity) {
        store.put(entity.getCode(), entity);
        return this;
    }

    @Override
    public Optional<LegalEntity> findByCode(LegalEntityCode code) {
        return Optional.ofNullable(store.get(code));
    }

    @Override
    public List<LegalEntity> findByOrganisationCode(OrganisationCode organisationCode) {
        return new ArrayList<>(store.values());
    }

    @Override
    public List<LegalEntity> findTradingClientsOfHub(LegalEntityCode hubCode) {
        return store.values().stream()
                .filter(e -> e.getRole() instanceof TradingClientRole role && role.connectedHubCode().equals(hubCode))
                .sorted(Comparator.comparing(e -> e.getCode().value()))
                .toList();
    }

    @Override
    public boolean belongsToOrganisation(LegalEntityCode code, OrganisationCode organisationCode) {
        LegalEntity entity = store.get(code);
        return entity == null || entity.getOrganisationCode().equals(organisationCode);
    }
}
