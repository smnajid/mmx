# Tasks: show-rejection-origin

## 1. Client order view

- [x] 1.1 **[frontend]** Write failing cases in `client-order-list.component.spec.ts`: a `TRADER` reject, a `ROUTING_FAILURE` reject and a `null`-origin reject each show their label with their reason; a `ROUTED` row shows none. Command: `npx ng test frontend --watch=false --include='src/app/features/client-orders/client-order-list.component.spec.ts'`
- [x] 1.2 **[frontend]** Add `core/models/rejection-origin.ts` and show the label above the reason in `client-order-list.component.ts`, until green

## 2. Order detail

- [x] 2.1 **[frontend]** Write failing cases in `order-details.component.spec.ts`: a ClientRepresentative sees "Rejection origin" for both origins and for `null`; a Trader does not see the entry. Command: `npx ng test frontend --watch=false --include='src/app/features/order-details/order-details.component.spec.ts'`
- [x] 2.2 **[frontend]** Add the entry in `order-details.component.ts`, gated by `isClientRepresentative()`, until green

## 3. Docs

- [ ] 3.1 **[docs]** Add the rejection origin to the **Client order view** entry in `CONTEXT.md`

## 4. Final verification

- [ ] 4.1 Run `npm run test` in `frontend/` — green
- [ ] 4.2 `npm run verify:contracts` and `openspec validate --all --strict` — green
