# Tasks: hub-remembers-refusals

Sections 1 to 4 belong to **backend**, section 5 to **docs-keeper**. There is no frontend code task. Run backend commands from `backend/`. `-am` is needed where an upstream module changes in this delivery, because the jars in `~/.m2` predate it. Loops marked `integration` need Docker; where containers are not allowed, CI is the authority (`docs/agents/remote-delivery.md`).

Where a test is first red only because something does not compile, also show that it can fail: break the behaviour by hand once, or rely on the mutation check in 4.6.

## 1. Contract first (backend)

- [x] 1.1 **[contract]** In `contracts/007-cross-org-routing/openapi.yaml`, wording only:
  - `POST /api/v1/cross-org/routed-orders` and the "Leg A" part of `info.description`: the hub keeps its first decision per `(originatingLegalEntityCode, routingId)`; a repeat of an accepted request gets the same accept, even after the value date; a repeat of a refused request gets the same `422` with the original reason, even if the cause was corrected; `400`, `401`, `403` and `5xx` are not decisions and are not remembered
  - `422`: add "the value date is before the hub's current date (UTC)", for every operation, and the unknown institution
  - `RoutedOrderRejectResponse.reason`: list the same causes, state that a repeat carries the original reason, and remove "or non-membership", which contradicts the `422` text
- [x] 1.2 **[contract]** Mirror 1.1 in `contracts/007-cross-org-routing/api-v1.md` ("Leg A", "Idempotency", "Resending and answers", "Error codes"), and replace the list of causes under "Routing-failure reject is HTTP-only" in `asyncapi-v1.md`. `asyncapi.yaml` and the JSON schemas do not change
- [x] 1.3 **[contract]** In `contracts/002-trader-orders-views/openapi.yaml` (`POST /api/v1/orders`) and under "1. Receive Order" in its `api-v1.md`, add that a `REJECTED` order is final: the same `externalOrderReference` returns it again, and a new attempt needs a new `externalOrderReference`
- [x] 1.4 **[contract]** Regenerate and compile both sides: `mvn -q -pl mmx-adapter-in-rest -am compile -DskipTests` in `backend/`, then `npm run verify:contracts` in `frontend/`. Both succeed with no change to tracked files outside `contracts/`

## 2. Hub: one decision per routed order, and the value date (backend)

- [x] 2.1 **[application]** Write failing cases in `AcceptRoutedHubOrderUseCaseTest` and `AcceptRoutedHubOrderIdempotencyTest`, with an in-memory fake of the new out-port in `support/`. Command: `mvn test -pl mmx-application -am -Dtest='AcceptRoutedHubOrderUseCaseTest,AcceptRoutedHubOrderIdempotencyTest' -Dsurefire.failIfNoSpecifiedTests=false`. Cases:
  - each refusal (unknown institution, closed to new business, missing hub counterparty account, grant) is recorded with its reason, and saves no order and schedules no outcome
  - a refused request that would now be accepted gets the original refusal and reason
  - an accept is recorded before the order is saved
  - when another decision already stands, an accept that lost to an accept answers accept, and an accept that lost to a refusal answers that refusal; neither saves an order or schedules an outcome
  - the same routing id from another originating LegalEntity is decided separately
  - a failed membership check records nothing
  - a repeat of an existing hub-side order is accepted, with no decision recorded

  The last case replaces `legARetry_uniqueViolationCollision_resolvesToExistingHubOrder_returnsSameAccept`, whose behaviour goes away: a `DuplicateRoutedHubOrderException` from `save` now reaches the caller
- [x] 2.2 **[application]** Add the `RoutedOrderDecisions` out-port (`port/out`, one method, `recordUnlessDecided`) and use it in `AcceptRoutedHubOrderService`. Remove the collision catch and correct the class javadoc, until green
- [x] 2.3 **[application]** Write failing value date cases in the same two classes, with the command of 2.1:
  - the day before `clock.today()` is refused with a reason that names the date, and the refusal is recorded
  - today is accepted
  - a Redemption with a passed value date is refused
  - a repeat of an accepted order is accepted after its value date
  - a repeat of a refusal keeps its first reason after the value date
- [x] 2.4 **[application]** Add the value date check as the first step of the evaluation in `AcceptRoutedHubOrderService`, until green. `mmx-domain` does not change

## 3. Client: Leg B under a row lock (backend)

- [x] 3.1 **[adapter-out-persistence]** Write failing cases in `JpaOrderRepositoryClientOrderTest` (`integration`) for `findRoutedClientOrderByRoutingIdForUpdate`: it waits for a concurrent writer and returns the status committed last; it does not return a hub-side order with the same routing id; it is empty for an unknown routing id. Command: `mvn test -pl mmx-adapter-out-persistence -am -Dtest=JpaOrderRepositoryClientOrderTest -Dsurefire.failIfNoSpecifiedTests=false`
- [x] 3.2 **[application, adapter-out-persistence]** Add the method to `OrderRepository` (`port/out`), `SpringDataOrderRepository` (`PESSIMISTIC_WRITE`), `JpaOrderRepository` and the in-memory fake, until green. Keep the unlocked method for local pairs
- [x] 3.3 **[application]** Write failing cases in `ApplyRemoteOrderOutcomeUseCaseTest`. Command: `mvn test -pl mmx-application -am -Dtest=ApplyRemoteOrderOutcomeUseCaseTest -Dsurefire.failIfNoSpecifiedTests=false`. Cases:
  - the locked read and the save happen inside one unit of work, and the unlocked read is not used
  - `ACCEPTED` on an order `REJECTED` with `ROUTING_FAILURE`, or with no origin, changes nothing and emits the signal once
  - `ACCEPTED` on an order `REJECTED` with `TRADER`, and on `ROUTED`, `EXECUTED` and `CANCELLED`, changes nothing and emits no signal
  - `EXECUTED` and `CANCELLED` on an order `REJECTED` with `ROUTING_FAILURE` raise `RoutedOrderPairIntegrityException` and save nothing
  - `REJECTED` on that order keeps its reason and origin
- [x] 3.4 **[application]** Give `ApplyRemoteOrderOutcomeService` the `UnitOfWork` and `OperationalSignalPort` ports, and add `emitAcceptedForRefusedOrder` to `OperationalSignalPort`, until green. `RemoteRoutingGatewayCircuitTest` implements the port with a lambda; replace that with a small recording class and leave its assertions alone
- [x] 3.5 **[adapter-out-integration]** Write failing `LoggingOperationalSignalAdapterTest` (`fast`): the new signal logs exactly one WARN line with the routing id and the LegalEntity. Command: `mvn test -pl mmx-adapter-out-integration -am -Dtest=LoggingOperationalSignalAdapterTest -Dsurefire.failIfNoSpecifiedTests=false`
- [x] 3.6 **[adapter-out-integration]** Implement the signal in `LoggingOperationalSignalAdapter`, until green

## 4. Bootstrap: migration, wiring and behaviour on PostgreSQL (backend)

- [x] 4.1 **[bootstrap]** Write failing `RoutedOrderDecisionIntegrationTest` (`integration`, `mmx.cross-org.role=hub`, set up like `CrossOrgHubDeploymentIntegrationTest`, with its own institution or grant so that the two classes do not disturb each other). Command: `mvn test -pl mmx-bootstrap -am -Dtest=RoutedOrderDecisionIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`. Cases, over HTTP unless stated:
  - a request refused for its grant, repeated after the grant is corrected, gets `422` with the same reason; no hub-side order and no outbox row exist
  - a refusal recorded in an open transaction makes a valid request for the same routing id wait; after the commit that request gets `422` with the recorded reason, and no order exists
  - the same set-up with a rollback: the waiting request gets `200`, and one order exists
  - several simultaneous valid requests for one routing id all get `200`; one order and one `ACCEPTED` outbox row exist
  - yesterday's value date gets `422` and today's gets `200`, both computed from the application's `Clock`; a request with a passed value date gets `200` when its hub-side order already exists
  - recording a decision without a transaction fails (direct call)
- [x] 4.2 **[adapter-out-persistence, bootstrap]** Add `V30__routed_order_decision.sql` (confirm that 30 is still free), the entity, the Spring Data repository with the native `INSERT … ON CONFLICT DO NOTHING`, and `JpaRoutedOrderDecisions` (`Propagation.MANDATORY`). Wire it for `role=hub` in `CrossOrgRoutingModuleConfiguration`, until green. `TransactionalAcceptRoutedHubOrderUseCase` stays as it is
- [x] 4.3 **[bootstrap]** Write failing cases in `RemoteIntakeLegAIntegrationTest`. Command: `mvn test -pl mmx-bootstrap -am -Dtest=RemoteIntakeLegAIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`. Cases:
  - while an open transaction holds a refused, uncommitted order, Leg B `ACCEPTED` for it waits; after the commit the order is still `REJECTED` with the hub's reason and `ROUTING_FAILURE`
  - after a refusal, the same `externalOrderReference` returns `200`, `REJECTED` and the same id, and the stub hub receives nothing more; a new reference sends a request with another routing id and becomes `ROUTED`

  The second case describes what intake already does, so it passes at once; show that it can fail
- [x] 4.4 **[bootstrap]** Pass `UnitOfWork` and `OperationalSignalPort` to `applyRemoteOrderOutcomeUseCase` in `CrossOrgRoutingModuleConfiguration`, until green
- [x] 4.5 **[bootstrap]** Confirm the architecture rules and test tags: `mvn test -pl mmx-bootstrap -am -Dtest='HexagonalArchitectureTest,TestCategoryTaggingTest' -Dsurefire.failIfNoSpecifiedTests=false`
- [x] 4.6 **[application]** Run `scripts/mutation-changed.py` from the repository root; no mutant survives on a changed line

## 5. Docs (docs-keeper)

- [x] 5.1 **[docs]** Amend `docs/adr/0006-*.md`: the hub gives one durable decision per routed order, a refusal is final, and only `200` and `422` are decisions. In `docs/adr/0007-*.md`, the hub validates the value date besides the grant; also correct the claim that it checks "currency managed-ness", which the code does not do. Verify with `scripts/check-doc-refs.sh`
- [x] 5.2 **[docs]** Update the `CONTEXT.md` entries **Cancelled / Rejected** (a routing failure is final; passed value date as a cause), **ValueDate** (the hub refuses a routed order once it has passed), **Routing id** (one decision, accept or refusal), **Leg A** (the decision is committed before the answer) and **Leg B** (row lock; never revives a refused order)
- [x] 5.3 **[docs]** Update `docs/agents/codebase-map.md` (V30, `RoutedOrderDecisions`), `.serena/memories/backend/core.md` (the insert decides, and why an exception would not work; the locked read must be the first read of the order in the transaction) and the row "Constraint, not read-check" in `docs/playbook/engineering-practices.md` (`ON CONFLICT DO NOTHING` instead of catching the violation). Verify with `scripts/check-doc-refs.sh`

## 6. Final verification

- [x] 6.1 Run full `cd backend && mvn test` — all modules green
- [x] 6.2 Run `openspec validate --all --strict` — green
