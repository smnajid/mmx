package com.mmx.order.adapter.out.messaging;

/** A leg-B record that cannot be decoded as {@code RoutingOutcomeV1}; never fixed by retrying. */
public class MalformedRoutingOutcomeException extends RuntimeException {

    public MalformedRoutingOutcomeException(String message) {
        super(message);
    }

    public MalformedRoutingOutcomeException(String message, Throwable cause) {
        super(message, cause);
    }
}
