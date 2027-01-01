package com.mmx.order.application.service;

import java.time.Duration;

/**
 * Deployment settings for the awaiting-hub wait, one per awaiting status: {@code received} bounds leg A (not
 * yet answered by the hub), {@code routed} bounds leg B (a hub trader). Presentational only.
 */
public record HubResponseThresholds(Duration received, Duration routed) {
}
