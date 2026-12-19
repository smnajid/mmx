package com.mmx.order.adapter.in.rest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

import com.mmx.order.adapter.in.rest.mapper.DelegatedGrantsRestMapper;
import com.mmx.order.application.port.in.ManageDelegatedGrantsUseCase;
import com.mmx.order.application.port.in.ScopeContext;
import com.mmx.order.application.port.out.ScopeContextProvider;
import com.mmx.order.domain.exception.InvalidDelegatedGrantException;
import com.mmx.order.domain.exception.UnauthorizedUserException;
import com.mmx.order.domain.model.LegalEntity;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.OrganisationCode;
import com.mmx.order.domain.model.Role;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;

@Tag("fast")
@ExtendWith(MockitoExtension.class)
class DelegatedGrantsControllerTest {

    private static final ScopeContext TRADER_LOC = new ScopeContext(new LegalEntityCode("LOC"), Role.TRADER);
    private static final String TRADING_CLIENTS_URL = "/api/v1/settings/delegated-grants/trading-clients";

    @Mock ManageDelegatedGrantsUseCase useCase;
    @Mock ScopeContextProvider scopeContextProvider;

    MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        when(scopeContextProvider.requireActiveScope()).thenReturn(TRADER_LOC);
        mockMvc =
                standaloneSetup(new DelegatedGrantsController(useCase, new DelegatedGrantsRestMapper(), scopeContextProvider))
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .build();
    }

    @Test
    void listHubTradingClients_returns200WithCodeAndOrganisation_inUseCaseOrder() throws Exception {
        LegalEntity loc = LegalEntity.tradingHub(new LegalEntityCode("LOC"), new OrganisationCode("LODH"));
        when(useCase.listTradingClients(TRADER_LOC))
                .thenReturn(
                        List.of(
                                LegalEntity.tradingClient(
                                        new LegalEntityCode("CGD"), new OrganisationCode("CGEG"), loc),
                                LegalEntity.tradingClient(
                                        new LegalEntityCode("PAR"), new OrganisationCode("LODH"), loc)));

        mockMvc.perform(get(TRADING_CLIENTS_URL).header("X-User-Id", "demo-trader"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].legalEntityCode").value("CGD"))
                .andExpect(jsonPath("$[0].organisationCode").value("CGEG"))
                .andExpect(jsonPath("$[1].legalEntityCode").value("PAR"))
                .andExpect(jsonPath("$[1].organisationCode").value("LODH"));
    }

    @Test
    void listHubTradingClients_unauthorisedUser_returns403() throws Exception {
        when(useCase.listTradingClients(TRADER_LOC)).thenThrow(new UnauthorizedUserException("Trader role required"));

        mockMvc.perform(get(TRADING_CLIENTS_URL).header("X-User-Id", "demo-client"))
                .andExpect(status().isForbidden());
    }

    @Test
    void createDelegatedGrant_nonClient_returns400ValidationError() throws Exception {
        when(useCase.createGrant(any()))
                .thenThrow(new InvalidDelegatedGrantException("Client SIN is not a TradingClient of this hub"));

        mockMvc.perform(
                        post("/api/v1/settings/delegated-grants")
                                .header("X-User-Id", "demo-trader")
                                .contentType(APPLICATION_JSON)
                                .content(
                                        """
                                        {"hubInstitutionCode":"BNP","clientLegalEntityCode":"SIN","currency":"EUR",
                                         "enabledTenors":["1M"],"enabledNoticePeriods":[]}
                                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
    }
}
