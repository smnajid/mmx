package com.mmx.order.adapter.in.rest;

import com.mmx.order.adapter.in.rest.generated.api.SessionApi;
import com.mmx.order.adapter.in.rest.generated.model.HeldScopesResponse;
import com.mmx.order.adapter.in.rest.generated.model.ReScopeRequest;
import com.mmx.order.adapter.in.rest.generated.model.ReScopeResponse;
import com.mmx.order.adapter.in.rest.generated.model.UserRole;
import com.mmx.order.application.port.in.HeldScopes;
import com.mmx.order.application.port.in.ListHeldScopesUseCase;
import com.mmx.order.application.port.in.ReScopeUseCase;
import com.mmx.order.application.port.in.ScopeContext;
import com.mmx.order.domain.model.LegalEntityCode;
import com.mmx.order.domain.model.MmxUserId;
import com.mmx.order.domain.model.Role;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SessionScopeController implements SessionApi {

    private final ReScopeUseCase reScopeUseCase;

    private final ListHeldScopesUseCase listHeldScopesUseCase;

    public SessionScopeController(ReScopeUseCase reScopeUseCase, ListHeldScopesUseCase listHeldScopesUseCase) {
        this.reScopeUseCase = reScopeUseCase;
        this.listHeldScopesUseCase = listHeldScopesUseCase;
    }

    @Override
    public ResponseEntity<HeldScopesResponse> listHeldScopes(String xUserId) {
        HeldScopes held = listHeldScopesUseCase.list(new MmxUserId(xUserId));
        HeldScopesResponse response =
                new HeldScopesResponse().activeScope(toResponse(held.activeScope().legalEntityCode(), held.activeScope().role()));
        held.heldScopes().forEach(s -> response.addHeldScopesItem(toResponse(s.legalEntityCode(), s.role())));
        return ResponseEntity.ok(response);
    }

    private static ReScopeResponse toResponse(LegalEntityCode code, Role role) {
        return new ReScopeResponse().legalEntityCode(code.value()).role(mapRole(role));
    }

    @Override
    public ResponseEntity<ReScopeResponse> reScopeSession(String xUserId, ReScopeRequest reScopeRequest) {
        ScopeContext scope =
                reScopeUseCase.reScope(
                        new MmxUserId(xUserId),
                        new LegalEntityCode(reScopeRequest.getLegalEntityCode()),
                        mapRole(reScopeRequest.getRole()));
        return ResponseEntity.ok(
                new ReScopeResponse()
                        .legalEntityCode(scope.legalEntityCode().value())
                        .role(mapRole(scope.role())));
    }

    private static Role mapRole(UserRole role) {
        return Role.valueOf(role.name());
    }

    private static UserRole mapRole(Role role) {
        return UserRole.fromValue(role.name());
    }
}
