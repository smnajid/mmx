import type { components } from '../api/generated/trader-orders-views';
import { OrderOperation } from './order-operation.enum';
import { OrderStatus } from './order-status.enum';
import { OrderType } from './order-type.enum';
import { HandoffStatus } from './handoff-status.enum';

type Schemas = components['schemas'];

/** Contract enum; the generated field drops the contract's `null`, so `WithAppOrderEnums` restores it. */
export type RejectionOrigin = Schemas['RejectionOrigin'];

type WithAppOrderEnums<T> = Omit<
  T,
  'orderType' | 'orderOperation' | 'status' | 'handoffStatus' | 'rejectionOrigin'
> & {
  orderType: OrderType;
  orderOperation: OrderOperation;
  status: OrderStatus;
  handoffStatus?: HandoffStatus | null;
  rejectionOrigin?: RejectionOrigin | null;
};

/** Contract-derived types from `contracts/002-trader-orders-views/openapi.yaml`. */
export type ReceiveOrderRequest = Omit<
  Schemas['ReceiveOrderRequest'],
  'orderType' | 'orderOperation'
> & {
  orderType: OrderType;
  orderOperation: OrderOperation;
};
export type ReceiveOrderResponse = Omit<Schemas['ReceiveOrderResponse'], 'status'> & {
  status: OrderStatus;
};
export type UpdateOrderRequest = Schemas['UpdateOrderRequest'];
export type ExecuteOrderRequest = Schemas['ExecuteOrderRequest'];
export type RejectOrderRequest = Schemas['RejectOrderRequest'];
export type OrderSummary = WithAppOrderEnums<Schemas['OrderSummaryResponse']>;
/** Client order list row; `executedRate` / `rejectionReason` come from the contract's summary. */
export type ClientOrderSummary = OrderSummary;
export type OrderDetails = WithAppOrderEnums<Schemas['OrderDetailsResponse']>;
export type ErrorDetail = Schemas['FieldError'];
export type ApiError = Schemas['ErrorResponse'];

/** Not in 002 contract; assign uses `X-User-Id` header. */
export interface AssignOrderRequest {
  traderId: string;
}
