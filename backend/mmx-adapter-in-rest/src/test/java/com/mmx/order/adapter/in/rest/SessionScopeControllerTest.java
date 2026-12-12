package com.mmx.order.adapter.in.rest;

import com.mmx.order.application.port.in.HeldScopes;
import com.mmx.order.application.port.in.ListHeldScopesUseCase;
import com.mmx.order.application.port.in.ReScopeUseCase;
import com.mmx.order.application.port.in.ScopeContext;
import com.mmx.order.domain.exception.UnauthorizedUserException;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MmxUserId;
import com.mmx.order.domain.model.Role;
import com.mmx.order.domain.model.UserScope;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

@Tag("fast")
@ExtendWith(MockitoExtension.class)
class SessionScopeControllerTest {

    @Mock
    ReScopeUseCase reScopeUseCase;

    @Mock
    ListHeldScopesUseCase listHeldScopesUseCase;

    MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc =
                standaloneSetup(new SessionScopeController(reScopeUseCase, listHeldScopesUseCase))
                        .setControllerAdvice(new GlobalExceptionHandler())
                        .build();
    }

    @Test
    void listHeldScopes_mapsHeldAndActiveScopes() throws Exception {
        UserScope loc = new UserScope(new LegalEntityCode("LOC"), Role.TRADER);
        UserScope par = new UserScope(new LegalEntityCode("PAR"), Role.CLIENT_REPRESENTATIVE);
        when(listHeldScopesUseCase.list(new MmxUserId("demo-trader")))
                .thenReturn(new HeldScopes(List.of(loc, par), ScopeContext.from(par)));

        mockMvc.perform(get("/api/v1/session/scopes").header("X-User-Id", "demo-trader"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.heldScopes.length()").value(2))
                .andExpect(jsonPath("$.heldScopes[0].legalEntityCode").value("LOC"))
                .andExpect(jsonPath("$.heldScopes[0].role").value("TRADER"))
                .andExpect(jsonPath("$.heldScopes[1].legalEntityCode").value("PAR"))
                .andExpect(jsonPath("$.heldScopes[1].role").value("CLIENT_REPRESENTATIVE"))
                .andExpect(jsonPath("$.activeScope.legalEntityCode").value("PAR"))
                .andExpect(jsonPath("$.activeScope.role").value("CLIENT_REPRESENTATIVE"));
    }

    @Test
    void listHeldScopes_unauthorisedUser_is403() throws Exception {
        when(listHeldScopesUseCase.list(new MmxUserId("ghost")))
                .thenThrow(new UnauthorizedUserException("Unknown MMXUser: ghost"));

        mockMvc.perform(get("/api/v1/session/scopes").header("X-User-Id", "ghost"))
                .andExpect(status().isForbidden());
    }
}
