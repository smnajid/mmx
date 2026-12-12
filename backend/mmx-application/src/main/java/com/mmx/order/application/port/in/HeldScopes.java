package com.mmx.order.application.port.in;

import com.mmx.order.domain.model.UserScope;

import java.util.List;

/** Scopes a user may use on this deployment, plus the one currently active. */
public record HeldScopes(List<UserScope> heldScopes, ScopeContext activeScope) {}
