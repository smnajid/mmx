package com.mmx.order.adapter.out.messaging;

/** How the leg-B consumer treats a failed record. */
public enum RoutingOutcomeFailureClass {
    PAIR_INTEGRITY,
    MALFORMED_PAYLOAD,
    TRANSIENT
}
