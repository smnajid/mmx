package com.mmx.order.application.port.in;

import com.mmx.order.domain.model.MmxUserId;

public interface ListHeldScopesUseCase {

    HeldScopes list(MmxUserId userId);
}
