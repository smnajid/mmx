package com.mmx.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * How long a client-side order may await its TradingHub before the wait is shown as overdue, bound from
 * {@code mmx.routing.awaiting-hub.*}: one threshold for {@code RECEIVED} (leg A, not yet answered by the hub)
 * and one for {@code ROUTED} (leg B, a hub trader). Applies to local routing too, so it is not a cross-org
 * setting.
 */
@ConfigurationProperties(prefix = "mmx.routing.awaiting-hub")
public record AwaitingHubProperties(Duration receivedOverdueAfter, Duration routedOverdueAfter) {}
