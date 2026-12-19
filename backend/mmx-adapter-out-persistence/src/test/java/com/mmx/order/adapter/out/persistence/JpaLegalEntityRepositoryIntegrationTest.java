package com.mmx.order.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.mmx.order.adapter.out.persistence.mapper.TenancyPersistenceMapper;
import com.mmx.order.adapter.out.persistence.repository.SpringDataLegalEntityRepository;
import com.mmx.order.domain.model.LegalEntity;
import com.mmx.order.domain.model.LegalEntityCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
class JpaLegalEntityRepositoryIntegrationTest {

    @Autowired JdbcTemplate jdbc;
    @Autowired SpringDataLegalEntityRepository springData;
    @Autowired TenancyPersistenceMapper mapper;

    JpaLegalEntityRepository repository;

    /**
     * Persistence test migrations stop before V26, so this test owns the cross-Organisation client (CGD@CGEG),
     * a second hub (ZRH) with its client (GVA) in a second Organisation, and a decoy TRADING_HUB row (DEC)
     * whose connected_hub_code is LOC, so the role predicate is exercised; it removes them afterwards.
     * LOC and PAR come from V18.
     */
    @BeforeEach
    void setUp() {
        repository = new JpaLegalEntityRepository(springData, mapper);
        cleanUp();
        jdbc.update("INSERT INTO organisation (code) VALUES ('CGEG')");
        jdbc.update("INSERT INTO organisation (code) VALUES ('ZRHO')");
        jdbc.update(
                "INSERT INTO legal_entity (code, organisation_code, role, connected_hub_code)"
                        + " VALUES ('CGD', 'CGEG', 'TRADING_CLIENT', 'LOC')");
        jdbc.update(
                "INSERT INTO legal_entity (code, organisation_code, role, connected_hub_code)"
                        + " VALUES ('DEC', 'LODH', 'TRADING_HUB', 'LOC')");
        jdbc.update(
                "INSERT INTO legal_entity (code, organisation_code, role, connected_hub_code)"
                        + " VALUES ('ZRH', 'ZRHO', 'TRADING_HUB', NULL)");
        jdbc.update(
                "INSERT INTO legal_entity (code, organisation_code, role, connected_hub_code)"
                        + " VALUES ('GVA', 'ZRHO', 'TRADING_CLIENT', 'ZRH')");
    }

    /** Children (rows referencing a hub) first, then the hub, then the Organisations. */
    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM legal_entity WHERE code IN ('GVA', 'CGD', 'DEC')");
        jdbc.update("DELETE FROM legal_entity WHERE code = 'ZRH'");
        jdbc.update("DELETE FROM organisation WHERE code IN ('CGEG', 'ZRHO')");
    }

    @Test
    void findTradingClientsOfHub_returnsOnlyThatHubsClients_crossOrgIncluded_orderedByCode_excludingHubRows() {
        assertThat(repository.findTradingClientsOfHub(new LegalEntityCode("LOC")))
                .extracting(e -> e.getCode().value(), e -> e.getOrganisationCode().value())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("CGD", "CGEG"),
                        org.assertj.core.groups.Tuple.tuple("PAR", "LODH"));
    }

    @Test
    void findTradingClientsOfHub_otherHub_returnsItsOwnClientOnly() {
        assertThat(repository.findTradingClientsOfHub(new LegalEntityCode("ZRH")))
                .extracting(LegalEntity::getCode)
                .containsExactly(new LegalEntityCode("GVA"));
    }
}
