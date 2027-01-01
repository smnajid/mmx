CREATE TABLE routed_order_decision (
    originating_legal_entity_code VARCHAR(3)   NOT NULL,
    routing_id                    UUID         NOT NULL,
    decision                      VARCHAR(20)  NOT NULL,
    reason                        VARCHAR(500),
    decided_at                    TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT pk_routed_order_decision PRIMARY KEY (originating_legal_entity_code, routing_id),
    CONSTRAINT ck_routed_order_decision CHECK (decision IN ('ACCEPTED', 'REFUSED')),
    CONSTRAINT ck_routed_order_decision_reason CHECK ((decision = 'REFUSED') = (reason IS NOT NULL))
);
