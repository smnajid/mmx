import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { OrderOperation } from '../../core/models/order-operation.enum';
import { OrderStatus } from '../../core/models/order-status.enum';
import { OrderType } from '../../core/models/order-type.enum';
import type { ClientOrderSummary } from '../../core/models/order.model';
import { TraderContextService } from '../../core/trader/trader-context.service';
import { ClientOrderListComponent } from './client-order-list.component';

function row(overrides: Partial<ClientOrderSummary> = {}): ClientOrderSummary {
  return {
    orderId: 'o-1',
    externalOrderReference: 'CLI-001',
    orderType: OrderType.ON_CALL,
    orderOperation: OrderOperation.SUBSCRIPTION,
    portfolioNumber: 'PF-1',
    currency: 'EUR',
    amount: 1_000_000,
    valueDate: '2026-08-01',
    status: OrderStatus.ROUTED,
    institutionCode: 'INST-1',
    createdAt: '2026-05-03T07:00:00Z',
    ...overrides,
  };
}

describe('ClientOrderListComponent', () => {
  let fixture: ComponentFixture<ClientOrderListComponent>;
  let httpMock: HttpTestingController;
  const activeScope = signal({ legalEntityCode: 'PAR', role: 'CLIENT_REPRESENTATIVE' });

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [ClientOrderListComponent],
      providers: [
        provideRouter([]),
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: TraderContextService, useValue: { traderId: signal('rep-1'), activeScope } },
      ],
    }).compileComponents();
    fixture = TestBed.createComponent(ClientOrderListComponent);
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => httpMock.verify());

  function expectList(orderType: string, status: string[] = []) {
    return httpMock.expectOne(
      (r) =>
        r.url === '/api/v1/orders/client' &&
        r.params.get('orderType') === orderType &&
        JSON.stringify(r.params.getAll('status') ?? []) === JSON.stringify(status),
    );
  }

  function page(content: ClientOrderSummary[], totalElements = content.length, p = 0) {
    return { content, totalElements, page: p, size: 20 };
  }

  const el = () => fixture.nativeElement as HTMLElement;

  it('loads ON-CALL orders by default with the X-User-Id header', () => {
    fixture.detectChanges();
    const req = expectList('ON_CALL');
    expect(req.request.headers.get('X-User-Id')).toBe('rep-1');
    req.flush(page([]));
    fixture.detectChanges();
    const tabs = el().querySelectorAll('[role="tab"]');
    expect(tabs[0].textContent?.trim()).toBe('ON-CALL');
    expect(tabs[0].getAttribute('aria-selected')).toBe('true');
    expect(tabs[1].textContent?.trim()).toBe('Term');
  });

  it('switches to Term and re-reads', () => {
    fixture.detectChanges();
    expectList('ON_CALL').flush(page([]));
    fixture.detectChanges();
    (el().querySelectorAll('[role="tab"]')[1] as HTMLElement).click();
    expectList('TERM').flush(page([]));
    fixture.detectChanges();
    expect(el().querySelectorAll('[role="tab"]')[1].getAttribute('aria-selected')).toBe('true');
  });

  it('passes the status filter to the API', () => {
    fixture.detectChanges();
    expectList('ON_CALL').flush(page([]));
    fixture.detectChanges();
    const select = el().querySelector('[data-testid="status-filter"]') as HTMLSelectElement;
    select.value = 'EXECUTED';
    select.dispatchEvent(new Event('change'));
    expectList('ON_CALL', ['EXECUTED']).flush(page([]));
  });

  it('renders status, executed rate and rejection reason', () => {
    fixture.detectChanges();
    expectList('ON_CALL').flush(
      page([
        row({ orderId: 'a', externalOrderReference: 'EXE-1', status: OrderStatus.EXECUTED, executedRate: 3.125 }),
        row({
          orderId: 'b',
          externalOrderReference: 'REJ-1',
          status: OrderStatus.REJECTED,
          rejectionReason: 'Counterparty limit',
        }),
      ]),
    );
    fixture.detectChanges();
    const rows = el().querySelectorAll('tbody tr');
    expect(rows.length).toBe(2);
    expect(rows[0].textContent).toContain('EXE-1');
    expect(rows[0].textContent).toContain('EXECUTED');
    expect(rows[0].textContent).toContain('3.125');
    expect(rows[1].textContent).toContain('REJECTED');
    expect(rows[1].textContent).toContain('Counterparty limit');
  });

  it('Refresh re-reads the current list', () => {
    fixture.detectChanges();
    expectList('ON_CALL').flush(page([]));
    fixture.detectChanges();
    (el().querySelector('[data-testid="refresh"]') as HTMLElement).click();
    expectList('ON_CALL').flush(page([row()]));
    fixture.detectChanges();
    expect(el().textContent).toContain('CLI-001');
  });

  it('pages forward and back', () => {
    fixture.detectChanges();
    expectList('ON_CALL').flush(page([row()], 45));
    fixture.detectChanges();
    (el().querySelector('[data-testid="next-page"]') as HTMLElement).click();
    const req = httpMock.expectOne(
      (r) => r.url === '/api/v1/orders/client' && r.params.get('page') === '1',
    );
    req.flush(page([row()], 45, 1));
    fixture.detectChanges();
    (el().querySelector('[data-testid="prev-page"]') as HTMLElement).click();
    httpMock
      .expectOne((r) => r.url === '/api/v1/orders/client' && r.params.get('page') === '0')
      .flush(page([row()], 45, 0));
  });

  it('opens /orders/:id when a row is clicked', () => {
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    fixture.detectChanges();
    expectList('ON_CALL').flush(page([row({ orderId: 'abc-123' })]));
    fixture.detectChanges();
    (el().querySelector('tbody tr') as HTMLElement).click();
    expect(navigate).toHaveBeenCalledWith(['/orders', 'abc-123']);
  });

  it('shows an error message when the load fails', () => {
    fixture.detectChanges();
    expectList('ON_CALL').flush({ message: 'Active role is not ClientRepresentative' }, { status: 403, statusText: 'Forbidden' });
    fixture.detectChanges();
    expect(el().querySelector('[role="alert"]')?.textContent).toContain('not ClientRepresentative');
  });

  it('shows an Institution column bound to institutionCode', () => {
    fixture.detectChanges();
    expectList('ON_CALL').flush(page([row({ institutionCode: 'INST-9' })]));
    fixture.detectChanges();
    const heads = Array.from(el().querySelectorAll('th')).map((th) => th.textContent?.trim());
    const idx = heads.indexOf('Institution');
    expect(idx).toBeGreaterThanOrEqual(0);
    expect(el().querySelectorAll('tbody tr:first-child td')[idx].textContent?.trim()).toBe('INST-9');
  });

  it('offers exactly All, Received, Routed, Executed, Rejected and Cancelled as status filters', () => {
    fixture.detectChanges();
    expectList('ON_CALL').flush(page([]));
    fixture.detectChanges();
    const options = Array.from(
      el().querySelectorAll('[data-testid="status-filter"] option'),
    ) as HTMLOptionElement[];
    expect(options.map((o) => o.textContent?.trim())).toEqual([
      'All',
      'Received',
      'Routed',
      'Executed',
      'Rejected',
      'Cancelled',
    ]);
    expect(options.map((o) => o.value)).toEqual([
      '',
      'RECEIVED',
      'ROUTED',
      'EXECUTED',
      'REJECTED',
      'CANCELLED',
    ]);
  });

  it('does not let an older response overwrite a newer one', () => {
    fixture.detectChanges();
    expectList('ON_CALL').flush(page([]));
    fixture.detectChanges();
    (el().querySelector('[data-testid="refresh"]') as HTMLElement).click();
    (el().querySelector('[data-testid="refresh"]') as HTMLElement).click();
    const reqs = httpMock.match((r) => r.url === '/api/v1/orders/client');
    expect(reqs.length).toBe(2);
    reqs[1].flush(page([row({ externalOrderReference: 'NEWER' })]));
    if (!reqs[0].cancelled) {
      reqs[0].flush(page([row({ externalOrderReference: 'OLDER' })]));
    }
    fixture.detectChanges();
    expect(el().textContent).toContain('NEWER');
    expect(el().textContent).not.toContain('OLDER');
  });

  it('re-reads the list when the active scope changes', () => {
    fixture.detectChanges();
    expectList('ON_CALL').flush(page([row({ externalOrderReference: 'OLD-LE' })]));
    fixture.detectChanges();
    activeScope.set({ legalEntityCode: 'XYZ', role: 'CLIENT_REPRESENTATIVE' });
    fixture.detectChanges();
    expectList('ON_CALL').flush(page([row({ externalOrderReference: 'NEW-LE' })]));
    fixture.detectChanges();
    expect(el().textContent).toContain('NEW-LE');
    expect(el().textContent).not.toContain('OLD-LE');
  });

  describe('rejection origin', () => {
    function reasonCell(index: number): HTMLElement {
      const heads = Array.from(el().querySelectorAll('th')).map((th) => th.textContent?.trim());
      const idx = heads.indexOf('Rejection reason');
      expect(idx).toBeGreaterThanOrEqual(0);
      return el().querySelectorAll('tbody tr')[index].querySelectorAll('td')[idx] as HTMLElement;
    }

    function load(rows: ClientOrderSummary[]) {
      fixture.detectChanges();
      expectList('ON_CALL').flush(page(rows));
      fixture.detectChanges();
    }

    it('shows "Refused by hub trader" above the reason of a TRADER reject', () => {
      load([row({ status: OrderStatus.REJECTED, rejectionOrigin: 'TRADER', rejectionReason: 'Desk declined' })]);
      const cell = reasonCell(0);
      const origin = cell.querySelector('.rejection-origin');
      expect(origin?.textContent?.trim()).toBe('Refused by hub trader');
      expect(cell.textContent).toContain('Desk declined');
      expect(cell.textContent?.indexOf('Refused by hub trader')).toBeLessThan(
        cell.textContent?.indexOf('Desk declined') ?? -1,
      );
    });

    it('shows "Routing failed" above the reason of a ROUTING_FAILURE reject', () => {
      load([
        row({ status: OrderStatus.REJECTED, rejectionOrigin: 'ROUTING_FAILURE', rejectionReason: 'No grant' }),
      ]);
      const cell = reasonCell(0);
      expect(cell.querySelector('.rejection-origin')?.textContent?.trim()).toBe('Routing failed');
      expect(cell.textContent).toContain('No grant');
    });

    it('shows "Origin not recorded" for a REJECTED row whose origin is null', () => {
      load([row({ status: OrderStatus.REJECTED, rejectionOrigin: null, rejectionReason: 'Old reject' })]);
      const cell = reasonCell(0);
      expect(cell.querySelector('.rejection-origin')?.textContent?.trim()).toBe('Origin not recorded');
      expect(cell.textContent).toContain('Old reject');
    });

    it('shows "Origin not recorded" for a REJECTED row without the origin key', () => {
      load([row({ status: OrderStatus.REJECTED, rejectionReason: 'Old reject' })]);
      expect(reasonCell(0).querySelector('.rejection-origin')?.textContent?.trim()).toBe('Origin not recorded');
    });

    it('shows the origin even when the reason is empty', () => {
      load([row({ status: OrderStatus.REJECTED, rejectionOrigin: 'TRADER', rejectionReason: null })]);
      expect(reasonCell(0).querySelector('.rejection-origin')?.textContent?.trim()).toBe('Refused by hub trader');
    });

    it('shows no origin on a ROUTED row, even if the payload carries one', () => {
      load([row({ status: OrderStatus.ROUTED, rejectionOrigin: 'TRADER' })]);
      const cell = reasonCell(0);
      expect(cell.querySelector('.rejection-origin')).toBeNull();
      expect(cell.textContent?.trim()).toBe('—');
    });

    it('does not add a column', () => {
      load([row()]);
      // 11 order columns plus "Awaiting hub"; the origin lives inside the reason cell.
      expect(el().querySelectorAll('th').length).toBe(12);
    });
  });

  describe('awaiting the hub', () => {
    const NOW = Date.parse('2026-05-03T12:00:00Z');
    const ago = (seconds: number) => new Date(NOW - seconds * 1000).toISOString();
    const waiting = (seconds: number, overrides: Partial<ClientOrderSummary> = {}) =>
      row({ awaitingHubSince: ago(seconds), hubResponseOverdueAfter: 'PT4H', ...overrides });

    beforeEach(() => {
      // Rebuild the component so that its ticker is created on the fake clock.
      fixture.destroy();
      vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
      vi.setSystemTime(NOW);
      fixture = TestBed.createComponent(ClientOrderListComponent);
    });

    afterEach(() => vi.useRealTimers());

    function load(rows: ClientOrderSummary[]) {
      fixture.detectChanges();
      expectList('ON_CALL').flush(page(rows));
      fixture.detectChanges();
    }

    function waitCell(index: number): HTMLElement {
      const heads = Array.from(el().querySelectorAll('th')).map((th) => th.textContent?.trim());
      const idx = heads.indexOf('Awaiting hub');
      expect(idx).toBeGreaterThanOrEqual(0);
      return el().querySelectorAll('tbody tr')[index].querySelectorAll('td')[idx] as HTMLElement;
    }

    const shown = (index: number) => waitCell(index).textContent?.replace(/\s+/g, ' ').trim();

    function advance(ms: number) {
      vi.advanceTimersByTime(ms);
      fixture.detectChanges();
    }

    it('shows the elapsed wait of a ROUTED row within its threshold, without an overdue marker', () => {
      load([waiting(47 * 60)]);
      expect(shown(0)).toBe('47m');
    });

    it('marks a ROUTED row past its threshold with a text marker', () => {
      load([waiting(2 * 3600 + 14 * 60, { hubResponseOverdueAfter: 'PT2H' })]);
      expect(shown(0)).toBe('2h 14m Overdue');
    });

    it('judges each row against the threshold in its own payload', () => {
      load([
        waiting(600, { orderId: 'a', status: OrderStatus.RECEIVED, hubResponseOverdueAfter: 'PT5M' }),
        waiting(600, { orderId: 'b' }),
      ]);
      expect(shown(0)).toBe('10m Overdue');
      expect(shown(1)).toBe('10m');
    });

    it('shows no wait on an EXECUTED row or on a row without awaitingHubSince', () => {
      load([
        row({ orderId: 'a', status: OrderStatus.EXECUTED }),
        row({ orderId: 'b', awaitingHubSince: null, hubResponseOverdueAfter: null }),
      ]);
      expect(shown(0)).toBe('');
      expect(shown(1)).toBe('');
    });

    it('advances the wait and marks it overdue without a refresh', () => {
      load([waiting(4 * 60 + 30, { hubResponseOverdueAfter: 'PT5M' })]);
      expect(shown(0)).toBe('4m');
      advance(30_000);
      expect(shown(0)).toBe('5m');
      advance(30_000);
      expect(shown(0)).toBe('5m Overdue');
    });

    it('measures a re-read list from the time it arrives, not from the last tick', () => {
      load([waiting(50)]);
      vi.setSystemTime(NOW + 20_000);
      (el().querySelector('[data-testid="refresh"]') as HTMLElement).click();
      expectList('ON_CALL').flush(page([waiting(50)]));
      fixture.detectChanges();
      expect(shown(0)).toBe('1m');
    });

    it('runs one ticker for the whole table and stops it on destroy', () => {
      load([waiting(10, { orderId: 'a' }), waiting(20, { orderId: 'b' }), waiting(30, { orderId: 'c' })]);
      expect(vi.getTimerCount()).toBe(1);
      fixture.destroy();
      expect(vi.getTimerCount()).toBe(0);
    });
  });
});
