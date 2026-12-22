import type { RejectionOrigin } from './order.model';

/** Keyed by the generated contract enum: a new contract value fails the typecheck here. */
const LABELS: Record<RejectionOrigin, string> = {
  TRADER: 'Refused by hub trader',
  ROUTING_FAILURE: 'Routing failed',
};

/** Wording for a REJECTED order's origin; `null`/`undefined` = rejected before origin tracking. */
export function rejectionOriginLabel(origin: RejectionOrigin | null | undefined): string {
  return origin ? LABELS[origin] : 'Origin not recorded';
}
