package com.mmx.order.application.support;

import com.mmx.order.application.port.out.ActiveScopeStore;
import com.mmx.order.domain.model.MmxUserId;
import com.mmx.order.domain.model.UserScope;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public final class InMemoryActiveScopeStore implements ActiveScopeStore {

    private final Map<MmxUserId, UserScope> store = new HashMap<>();

    @Override
    public Optional<UserScope> getActiveScope(MmxUserId userId) {
        return Optional.ofNullable(store.get(userId));
    }

    @Override
    public void setActiveScope(MmxUserId userId, UserScope scope) {
        store.put(userId, scope);
    }
}
