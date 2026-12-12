package com.mmx.order.application.service;

import com.mmx.order.application.port.in.ScopeContext;
import com.mmx.order.domain.exception.UnauthorizedUserException;
import com.mmx.order.domain.model.Role;

/** Desk queues and desk mutations are Trader-only; order detail reads are not guarded here. */
final class DeskRoleGuard {

    private DeskRoleGuard() {}

    static void requireTrader(ScopeContext scope) {
        if (scope.role() != Role.TRADER) {
            throw new UnauthorizedUserException("Desk operations require the TRADER role");
        }
    }
}
