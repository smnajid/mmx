## ADDED Requirements

### Requirement: Dead-letter channel for the routed-order-outcome consumer

Each deployment that consumes a `mmx.routed-order-outcome.{hubOrgCode}` channel SHALL own a dead-letter topic `mmx.routed-order-outcome.{hubOrgCode}.dlq.{consumerOrgCode}`, where `{consumerOrgCode}` is its own `OrganisationCode`. It quarantines the records that `order-routing` classifies as unappliable:

- a broken pair (`RoutedOrderPairIntegrityException`) that recurs across the bounded attempt count;
- a malformed payload, on its first failure.

The dead-letter topic SHALL be produced and owned by the consuming deployment; the producing hub deployment SHALL be unaware of it and SHALL hold no ACL on it. Each consuming Organisation SHALL have its own dead-letter topic. The channel, its producing operation, and its record shape SHALL be declared contract-first in `contracts/007-cross-org-routing/asyncapi.yaml` (+ `asyncapi-v1.md` mirror) before the consumer publishes to it.

A dead-letter record SHALL carry the original key and value unchanged, plus these diagnostics as headers:

- failure class (`PAIR_INTEGRITY` | `MALFORMED_PAYLOAD`);
- failure reason;
- source topic, partition and offset;
- attempt count;
- detected-at timestamp.

A dead-lettered record SHALL require manual reconciliation; the system SHALL NOT automatically replay dead-lettered records. Records failing for transient causes (e.g. database unavailability) SHALL NOT reach the dead-letter topic.

#### Scenario: The dead-letter topic is consumer-owned

- **WHEN** CGEG cannot apply a leg-B outcome from `mmx.routed-order-outcome.LODH` after the configured attempts
- **THEN** the record is published to `mmx.routed-order-outcome.LODH.dlq.CGEG`, which CGEG owns and produces to; LODH is not involved

#### Scenario: A malformed record is dead-lettered with its class

- **WHEN** CGEG receives a record on `mmx.routed-order-outcome.LODH` whose value cannot be decoded as `RoutingOutcomeV1`
- **THEN** the undecodable value is published unchanged to `mmx.routed-order-outcome.LODH.dlq.CGEG` with failure class `MALFORMED_PAYLOAD`

#### Scenario: No automatic replay

- **WHEN** a record has been published to the dead-letter topic
- **THEN** the system does not re-inject it into the primary topic; reconciliation is a manual operational act

#### Scenario: The dead-letter channel is declared in AsyncAPI

- **WHEN** the cross-org async contract is reviewed for this delivery
- **THEN** `contracts/007-cross-org-routing/asyncapi.yaml` declares the dead-letter channel, the consumer-owned send operation, and the record's key, value, and diagnostic headers, and `asyncapi-v1.md` describes them

---

### Requirement: Routing-outcome relay retries until published, in creation order

The hub deployment's routing-outcome relay SHALL NOT abandon a routed-order-outcome outbox row. Unlike the back-office handoff relay, it has no terminal `FAILED` state.

- On a publish failure, the row SHALL stay `PENDING`. The relay SHALL record the attempt count and the attempt time, and SHALL retry the row after a capped exponential backoff (configurable initial and maximum delay).
- Retrying SHALL continue, without an attempt limit, until the broker acknowledges the publish. Only then does the row become `PUBLISHED`.
- Rows SHALL be published in creation order. While the oldest `PENDING` row waits for its backoff, no later row SHALL be published, so an outcome never overtakes an earlier outcome of the same pair (e.g. `EXECUTED` before `ACCEPTED`).

#### Scenario: A failed publish stays pending and is retried after backoff

- **WHEN** publishing a routed-order-outcome row fails
- **THEN** the row stays `PENDING` with its attempt count incremented, and it is not retried before its backoff delay has elapsed

#### Scenario: The relay never marks a routed-order-outcome row FAILED

- **WHEN** the broker is unavailable for many more attempts than the back-office handoff relay's maximum
- **THEN** the row is still `PENDING`, the delay between attempts stays at the configured maximum, and the row is published once the broker is back

#### Scenario: A later outcome does not overtake a pending one

- **WHEN** an `ACCEPTED` row is waiting for its backoff and a later `EXECUTED` row for the same pair is `PENDING`
- **THEN** the relay publishes nothing until the `ACCEPTED` row is published, and then publishes the `EXECUTED` row

---

### Requirement: Operational signals for the routed-order-outcome channel

MMX SHALL emit exactly these signals for the routed-order-outcome channel, as metrics readable through the actuator `metrics` endpoint:

- **(a) Oldest unpublished outbox age** (hub deployment): the age of the oldest routed-order-outcome outbox row that is not `PUBLISHED`, counting `PENDING` and any `FAILED` row left by an earlier relay version; zero when there is none.
- **(b) Dead-lettered count** (consumer deployment): a counter of records published to the dead-letter topic, by failure class. It is available at zero before the first dead-letter.

The measurement of stuck remote client-side orders is governed by `order-routing`.

Consumer lag and broker health SHALL come from the Kafka client metrics that the framework binds for the routed-order-outcome consumer and producer. MMX SHALL NOT add code for them. Alert thresholds, alert rules, and the metrics backend SHALL be owned by the platform: this requirement fixes what MMX exposes, not how it is alerted.

#### Scenario: Unpublished outbox age grows while the broker is down

- **WHEN** the hub executes a remote hub-side order while the broker is unavailable
- **THEN** the oldest unpublished outbox age reflects the time since that row was created, and returns to zero once the row is published

#### Scenario: A legacy FAILED row stays visible

- **WHEN** a routed-order-outcome outbox row was left `FAILED` by an earlier relay version
- **THEN** the oldest unpublished outbox age counts it until operations re-queue it

#### Scenario: Each dead-letter is counted by class

- **WHEN** the consumer dead-letters one broken-pair record and one malformed record
- **THEN** the dead-lettered counter reads 1 for `PAIR_INTEGRITY` and 1 for `MALFORMED_PAYLOAD`, and an ERROR log identifies each record

#### Scenario: Consumer lag comes from the Kafka client metrics

- **WHEN** operations look for the routed-order-outcome consumer lag through the actuator `metrics` endpoint
- **THEN** it is available as a Kafka consumer client metric, with no MMX-specific meter
