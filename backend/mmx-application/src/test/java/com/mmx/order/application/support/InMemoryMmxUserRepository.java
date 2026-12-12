package com.mmx.order.application.support;

import com.mmx.order.application.port.out.MmxUserRepository;
import com.mmx.order.domain.model.MmxUser;
import com.mmx.order.domain.model.MmxUserId;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public final class InMemoryMmxUserRepository implements MmxUserRepository {

    private final Map<MmxUserId, MmxUser> store = new HashMap<>();

    public InMemoryMmxUserRepository put(MmxUser user) {
        store.put(user.getId(), user);
        return this;
    }

    @Override
    public Optional<MmxUser> findById(MmxUserId id) {
        return Optional.ofNullable(store.get(id));
    }

    @Override
    public MmxUser save(MmxUser user) {
        store.put(user.getId(), user);
        return user;
    }
}
