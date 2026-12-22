import { DecimalPipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, DestroyRef, computed, effect, inject, signal, untracked } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Router } from '@angular/router';
import { Subject, catchError, map, of, switchMap, tap } from 'rxjs';
import { OrderApiService } from '../../core/api/order-api.service';
import { formatWait, isOverdue } from '../../core/models/awaiting-hub';
import { formatHttpError } from '../../core/http/format-http-error';
import type { ClientOrderSummary } from '../../core/models/order.model';
import { OrderStatus } from '../../core/models/order-status.enum';
import { rejectionOriginLabel } from '../../core/models/rejection-origin';
import { OrderType } from '../../core/models/order-type.enum';
import { TraderContextService } from '../../core/trader/trader-context.service';
import { StatusBadgeComponent } from '../../shared/components/status-badge.component';

const PAGE_SIZE = 20;
const TICK_MS = 30_000;

@Component({
  selector: 'mmx-client-order-list',
  standalone: true,
  imports: [DecimalPipe, StatusBadgeComponent],
  template: `
    <section class="feature">
      <header class="feature-head">
        <div class="feature-head-row">
          <h1>Orders</h1>
          <button type="button" class="refresh" data-testid="refresh" (click)="load()">Refresh</button>
        </div>
        <p class="lede">Orders your organisation sent to its trading hub, with their outcome.</p>
      </header>

      <div class="toolbar">
        <nav class="tabs" role="tablist" aria-label="Product mode">
          <button
            type="button"
            role="tab"
            [class.active]="orderType() === onCall"
            [attr.aria-selected]="orderType() === onCall"
            (click)="selectType(onCall)"
          >
            ON-CALL
          </button>
          <button
            type="button"
            role="tab"
            [class.active]="orderType() === term"
            [attr.aria-selected]="orderType() === term"
            (click)="selectType(term)"
          >
            Term
          </button>
        </nav>
        <label class="filter">
          <span class="filter-label">Status</span>
          <select data-testid="status-filter" (change)="selectStatus($any($event.target).value)">
            <option value="">All</option>
            @for (s of statuses; track s.value) {
              <option [value]="s.value" [selected]="status() === s.value">{{ s.label }}</option>
            }
          </select>
        </label>
      </div>

      @if (loading()) {
        <p class="state">Loading orders…</p>
      } @else if (error()) {
        <p class="state state-error" role="alert">{{ error() }}</p>
      } @else if (orders().length === 0) {
        <p class="state">No orders.</p>
      } @else {
        <div class="scroll">
          <table>
            <thead>
              <tr>
                <th>External ref</th>
                <th>Portfolio</th>
                <th class="num">Amount</th>
                <th>Ccy</th>
                <th>Value date</th>
                <th>{{ orderType() === term ? 'Tenor' : 'Notice period' }}</th>
                <th>Operation</th>
                <th>Institution</th>
                <th>Status</th>
                <th>Awaiting hub</th>
                <th class="num">Executed rate</th>
                <th>Rejection reason</th>
              </tr>
            </thead>
            <tbody>
              @for (row of orders(); track row.orderId) {
                <tr class="clickable" (click)="open(row)">
                  <td class="mono">{{ row.externalOrderReference }}</td>
                  <td class="mono">{{ row.portfolioNumber }}</td>
                  <td class="num mono">{{ row.amount | number: '1.2-2' }}</td>
                  <td class="mono">{{ row.currency }}</td>
                  <td class="mono">{{ row.valueDate }}</td>
                  <td class="mono">{{ (orderType() === term ? row.tenor : row.noticePeriod) || '—' }}</td>
                  <td><span class="op">{{ row.orderOperation }}</span></td>
                  <td class="mono">{{ row.institutionCode || '—' }}</td>
                  <td><mmx-status-badge [status]="row.status" /></td>
                  <td class="mono wait">
                    @if (row.awaitingHubSince) {
                      {{ waitOf(row.awaitingHubSince) }}
                      @if (overdue(row)) {
                        <span class="overdue">Overdue</span>
                      }
                    }
                  </td>
                  <td class="num mono">
                    @if (row.executedRate !== null && row.executedRate !== undefined) {
                      {{ row.executedRate | number: '1.2-8' }}
                    } @else {
                      —
                    }
                  </td>
                  <td>
                    @if (row.status === rejected) {
                      <span class="rejection-origin" [attr.data-origin]="row.rejectionOrigin ?? 'UNKNOWN'">{{
                        originLabel(row.rejectionOrigin)
                      }}</span>
                    }
                    {{ row.rejectionReason || '—' }}
                  </td>
                </tr>
              }
            </tbody>
          </table>
        </div>
        <footer class="pager">
          <button type="button" data-testid="prev-page" [disabled]="page() === 0" (click)="goTo(page() - 1)">
            Previous
          </button>
          <span class="mono">Page {{ page() + 1 }} of {{ pageCount() }}</span>
          <button
            type="button"
            data-testid="next-page"
            [disabled]="page() + 1 >= pageCount()"
            (click)="goTo(page() + 1)"
          >
            Next
          </button>
        </footer>
      }
    </section>
  `,
  styles: `
    .feature {
      max-width: 1120px;
      margin: 0 auto;
    }

    .feature-head {
      margin-bottom: 1.25rem;
    }

    .feature-head-row {
      display: flex;
      align-items: baseline;
      justify-content: space-between;
      gap: 1rem;
      flex-wrap: wrap;
    }

    h1 {
      font-family: var(--font-display);
      font-weight: 600;
      font-size: 1.75rem;
      letter-spacing: -0.02em;
      margin: 0 0 0.35rem;
      color: var(--mmx-text);
    }

    .lede {
      margin: 0;
      max-width: 52ch;
      color: var(--mmx-text-muted);
      font-size: 0.95rem;
      line-height: 1.45;
    }

    .refresh,
    .pager button,
    .tabs button {
      font-family: var(--font-mono);
      font-size: 0.72rem;
      font-weight: 600;
      letter-spacing: 0.06em;
      text-transform: uppercase;
      padding: 0.45rem 0.75rem;
      border-radius: 4px;
      border: 1px solid var(--mmx-border);
      background: var(--mmx-surface-elevated);
      color: var(--mmx-accent);
      cursor: pointer;
    }

    .refresh:hover,
    .pager button:hover:not(:disabled),
    .tabs button:hover {
      background: var(--mmx-accent-dim);
      border-color: var(--mmx-accent);
    }

    .pager button:disabled {
      opacity: 0.45;
      cursor: not-allowed;
    }

    .toolbar {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 1rem;
      flex-wrap: wrap;
      margin-bottom: 1rem;
    }

    .tabs {
      display: flex;
      gap: 0.4rem;
    }

    .tabs button.active {
      background: var(--mmx-accent-dim);
      border-color: var(--mmx-accent);
    }

    .filter {
      display: flex;
      align-items: center;
      gap: 0.5rem;
    }

    .filter-label {
      font-family: var(--font-mono);
      font-size: 0.65rem;
      font-weight: 600;
      letter-spacing: 0.08em;
      text-transform: uppercase;
      color: var(--mmx-text-muted);
    }

    select {
      font-family: var(--font-mono);
      font-size: 0.78rem;
      padding: 0.4rem 0.55rem;
      border-radius: 4px;
      border: 1px solid var(--mmx-border);
      background: var(--mmx-surface-elevated);
      color: var(--mmx-text);
    }

    .scroll {
      overflow-x: auto;
      border: 1px solid var(--mmx-border);
      border-radius: 6px;
      background: var(--mmx-surface);
      box-shadow: 0 12px 40px rgba(0, 0, 0, 0.35);
    }

    table {
      width: 100%;
      border-collapse: collapse;
      font-size: 0.875rem;
    }

    thead {
      background: var(--mmx-surface-elevated);
    }

    th {
      text-align: left;
      font-family: var(--font-mono);
      font-size: 0.65rem;
      font-weight: 600;
      letter-spacing: 0.08em;
      text-transform: uppercase;
      color: var(--mmx-text-muted);
      padding: 0.65rem 0.85rem;
      border-bottom: 1px solid var(--mmx-border);
    }

    th.num,
    td.num {
      text-align: right;
      font-variant-numeric: tabular-nums;
    }

    td {
      padding: 0.55rem 0.85rem;
      border-bottom: 1px solid rgba(255, 255, 255, 0.05);
      vertical-align: middle;
    }

    tr.clickable {
      cursor: pointer;
    }

    tbody tr:hover {
      background: rgba(232, 168, 56, 0.04);
    }

    .mono {
      font-family: var(--font-mono);
      font-size: 0.8125rem;
    }

    .op {
      font-family: var(--font-mono);
      font-size: 0.75rem;
      color: var(--mmx-text-muted);
    }

    .wait {
      white-space: nowrap;
      font-variant-numeric: tabular-nums;
    }

    .overdue {
      margin-left: 0.4rem;
      padding: 0.1rem 0.35rem;
      border: 1px solid currentColor;
      border-radius: 3px;
      font-size: 0.65rem;
      font-weight: 600;
      letter-spacing: 0.08em;
      text-transform: uppercase;
      color: var(--mmx-accent);
    }

    .rejection-origin {
      display: block;
      font-family: var(--font-mono);
      font-size: 0.65rem;
      font-weight: 600;
      letter-spacing: 0.08em;
      text-transform: uppercase;
      color: var(--mmx-text-muted);
    }

    .rejection-origin[data-origin='ROUTING_FAILURE'] {
      color: var(--mmx-accent);
    }

    .pager {
      display: flex;
      align-items: center;
      justify-content: flex-end;
      gap: 0.75rem;
      margin-top: 0.85rem;
      color: var(--mmx-text-muted);
    }

    .state {
      margin: 0;
      padding: 1.25rem;
      font-style: italic;
      color: var(--mmx-text-muted);
      border: 1px dashed var(--mmx-border);
      border-radius: 6px;
      background: var(--mmx-surface);
    }

    .state-error {
      color: #fda4af;
      border-style: solid;
      font-style: normal;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ClientOrderListComponent {
  private readonly api = inject(OrderApiService);
  private readonly user = inject(TraderContextService);
  private readonly router = inject(Router);

  readonly onCall = OrderType.ON_CALL;
  readonly term = OrderType.TERM;
  readonly rejected = OrderStatus.REJECTED;
  readonly originLabel = rejectionOriginLabel;
  readonly statuses: { value: OrderStatus; label: string }[] = [
    { value: OrderStatus.RECEIVED, label: 'Received' },
    { value: OrderStatus.ROUTED, label: 'Routed' },
    { value: OrderStatus.EXECUTED, label: 'Executed' },
    { value: OrderStatus.REJECTED, label: 'Rejected' },
    { value: OrderStatus.CANCELLED, label: 'Cancelled' },
  ];

  readonly orderType = signal<OrderType>(OrderType.ON_CALL);
  readonly status = signal<OrderStatus | ''>('');
  readonly page = signal(0);
  readonly total = signal(0);
  readonly orders = signal<ClientOrderSummary[]>([]);
  readonly loading = signal(true);
  readonly error = signal<string | null>(null);
  readonly pageCount = computed(() => Math.max(1, Math.ceil(this.total() / PAGE_SIZE)));
  /** One clock for every row's wait. */
  private readonly now = signal(Date.now());

  private readonly requests = new Subject<void>();

  constructor() {
    const ticker = setInterval(() => this.now.set(Date.now()), TICK_MS);
    inject(DestroyRef).onDestroy(() => clearInterval(ticker));

    this.requests
      .pipe(
        switchMap(() =>
          this.api
            .listClientOrders(this.user.traderId(), {
              orderType: this.orderType(),
              status: this.status() ? [this.status() as OrderStatus] : undefined,
              page: this.page(),
              size: PAGE_SIZE,
            })
            .pipe(
              map((res) => ({ res, err: null as unknown })),
              catchError((err) => of({ res: null, err })),
            ),
        ),
        tap(({ res, err }) => {
          this.loading.set(false);
          if (res) {
            this.now.set(Date.now());
            this.orders.set(res.content ?? []);
            this.total.set(res.totalElements ?? 0);
          } else {
            this.error.set(formatHttpError(err, 'Could not load orders. Is the API running?'));
          }
        }),
        takeUntilDestroyed(inject(DestroyRef)),
      )
      .subscribe();

    // Initial load, and a re-read whenever the active scope (LegalEntity) changes.
    effect(() => {
      this.user.activeScope();
      untracked(() => this.load());
    });
  }

  selectType(type: OrderType): void {
    this.orderType.set(type);
    this.page.set(0);
    this.load();
  }

  selectStatus(value: string): void {
    this.status.set(value as OrderStatus | '');
    this.page.set(0);
    this.load();
  }

  goTo(page: number): void {
    this.page.set(page);
    this.load();
  }

  open(row: ClientOrderSummary): void {
    void this.router.navigate(['/orders', row.orderId]);
  }

  waitOf(since: string): string {
    return formatWait(this.now() - Date.parse(since));
  }

  overdue(row: ClientOrderSummary): boolean {
    const { awaitingHubSince: since, hubResponseOverdueAfter: threshold } = row;
    return !!since && !!threshold && isOverdue(since, threshold, this.now());
  }

  load(): void {
    this.loading.set(true);
    this.error.set(null);
    this.requests.next();
  }
}
