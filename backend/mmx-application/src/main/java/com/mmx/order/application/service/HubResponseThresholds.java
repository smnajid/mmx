package com.mmx.order.application.service;

import java.time.Duration;

/**
 * Deployment settings for the awaiting-hub wait, one per awaiting status: {@code received} bounds leg A (a
 * synchronous call), {@code routed} bounds leg B (a hub trader). Presentational only.
 */
public record HubResponseThresholds(Duration received, Duration routed) {
}
