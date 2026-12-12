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
});
