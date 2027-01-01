-- Leg-A request outbox: the client deployment commits the request same-tx as the client-side order, and the
-- leg-A relay resends it until the hub answers or leg B closes the wait. One request per routing id.
CREATE TABLE leg_a_request_outbox (
    routing_id         UUID        NOT NULL,
    client_order_id    UUID        NOT NULL,
    payload            TEXT        NOT NULL,
    status             VARCHAR(20) NOT NULL,
    attempts           INT         NOT NULL,
    last_attempt_at    TIMESTAMP WITH TIME ZONE NOT NULL,
    next_attempt_at    TIMESTAMP WITH TIME ZONE NOT NULL,
    created_at         TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_leg_a_request_outbox PRIMARY KEY (routing_id),
    CONSTRAINT fk_leg_a_request_outbox_order FOREIGN KEY (client_order_id) REFERENCES money_market_order (id)
);

CREATE INDEX idx_leg_a_request_outbox_status_next ON leg_a_request_outbox (status, next_attempt_at);
