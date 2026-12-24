import { ComponentFixture, TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { ActivatedRoute, convertToParamMap, provideRouter } from '@angular/router';
import { of } from 'rxjs';

import { OrderCreationApiService } from '../../core/api/order-creation-api.service';
import { OrderApiService } from '../../core/api/order-api.service';
import type { OrderDetails } from '../../core/models/order.model';
import { OrderOperation } from '../../core/models/order-operation.enum';
import { OrderStatus } from '../../core/models/order-status.enum';
import { OrderType } from '../../core/models/order-type.enum';
import { TraderContextService } from '../../core/trader/trader-context.service';
import { OrderDetailsComponent } from './order-details.component';

function stubDetails(overrides: Partial<OrderDetails> = {}): OrderDetails {
  return {
    orderId: 'order-fixture-1',
    externalOrderReference: 'MMX-DTLS-UNIT',
    orderType: OrderType.TERM,
    orderOperation: OrderOperation.SUBSCRIPTION,
    portfolioNumber: 'PF-U',
    currency: 'EUR',
    amount: 2_000_000,
    valueDate: '2026-08-01',
    minimumRate: null,
    tenor: '6M',
    noticePeriod: null,
    sourceContractNumber: null,
    status: OrderStatus.RECEIVED,
    assignedTraderId: null,
    assignedAt: null,
    executedRate: null,
    institutionCode: null,
    counterparty: null,
    executionTime: null,
    dealingReference: null,
    generatedContractNumber: null,
    rejectionReason: null,
    createdAt: '2026-05-03T07:00:00Z',
    updatedAt: '2026-05-03T07:00:00Z',
    ...overrides,
  };
}

describe('OrderDetailsComponent', () => {
  let fixture: ComponentFixture<OrderDetailsComponent>;

  const scopeRole = signal<'TRADER' | 'CLIENT_REPRESENTATIVE'>('TRADER');
  const getOrderDetails = vi.fn();
  const executeOrder = vi.fn();
  const listTermCounterparties = vi.fn();
  const listOnCallCounterparties = vi.fn();
  const apiStub: Pick<
    OrderApiService,
    | 'getOrderDetails'
    | 'assignOrder'
    | 'unassignOrder'
    | 'cancelOrder'
    | 'rejectOrder'
    | 'updateOrder'
    | 'executeOrder'
  > = {
    getOrderDetails,
    assignOrder: vi.fn(),
    unassignOrder: vi.fn(),
    cancelOrder: vi.fn(),
    rejectOrder: vi.fn(),
    updateOrder: vi.fn(),
    executeOrder,
  };

  beforeEach(async () => {
    vi.clearAllMocks();
    scopeRole.set('TRADER');
    listTermCounterparties.mockReturnValue(
      of({
        counterparties: [
          {
            institutionCode: 'QNB-01',
            displayName: 'QNB',
            rate: 2.15,
            rateDate: '2026-06-20',
            indicative: false,
          },
        ],
      }),
    );
    listOnCallCounterparties.mockReturnValue(
      of({
        counterparties: [
          {
            institutionCode: 'QNB-01',
            displayName: 'QNB',
            rate: 2.15,
            rateDate: '2026-06-20',
            indicative: false,
          },
        ],
      }),
    );

    await TestBed.configureTestingModule({
      imports: [OrderDetailsComponent],
      providers: [
        provideRouter([]),
        { provide: OrderApiService, useValue: apiStub },
        {
          provide: OrderCreationApiService,
          useValue: {
            listTermCounterparties,
            listOnCallCounterparties,
          },
        },
        {
          provide: TraderContextService,
          useValue: {
            traderId: signal('trader-self'),
            activeScope: signal({ legalEntityCode: 'LOC', role: 'TRADER' }),
            isClientRepresentative: () => scopeRole() === 'CLIENT_REPRESENTATIVE',
          },
        },
        {
          provide: ActivatedRoute,
          useValue: {
            paramMap: of(convertToParamMap({ id: 'order-fixture-1' })),
            queryParamMap: of(convertToParamMap({ ws: 'term', queue: 'assigned' })),
            snapshot: {
              paramMap: convertToParamMap({ id: 'order-fixture-1' }),
              queryParamMap: convertToParamMap({ ws: 'term', queue: 'assigned' }),
            },
          },
        },
      ],
    }).compileComponents();

    fixture = TestBed.createComponent(OrderDetailsComponent);
  });

  it('uses back link to the queue from query params', async () => {
    getOrderDetails.mockReturnValue(of(stubDetails({ status: OrderStatus.RECEIVED })));
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const back = fixture.nativeElement.querySelector('.crumb a') as HTMLAnchorElement | null;
    expect(back?.getAttribute('href')).toContain('/term/assigned');
  });

  it('client representative sees a read-only order: no trader actions, back link to /client/orders', async () => {
    scopeRole.set('CLIENT_REPRESENTATIVE');
    getOrderDetails.mockReturnValue(
      of(
        stubDetails({
          status: OrderStatus.ASSIGNED,
          assignedTraderId: 'trader-self',
          counterparty: 'QNB',
          institutionCode: 'QNB-01',
        }),
      ),
    );
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent).toContain('MMX-DTLS-UNIT');
    expect(el.querySelector('.actions')).toBeNull();
    expect(el.querySelector('mmx-order-update-form')).toBeNull();
    expect(el.querySelector('mmx-order-execution-form')).toBeNull();
    expect(el.textContent).not.toContain('Assign to me');
    expect(el.textContent).not.toContain('Cancel order');
    expect(el.textContent).not.toContain('Reject');
    const back = el.querySelector('.crumb a') as HTMLAnchorElement;
    expect(back.getAttribute('href')).toBe('/client/orders');
    expect(back.textContent).toContain('Orders');
  });

  it('shows receive-phase actions for RECEIVED', async () => {
    getOrderDetails.mockReturnValue(of(stubDetails({ status: OrderStatus.RECEIVED })));
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('Back to Assigned');
    expect(text).toContain('Assign to me');
    expect(text).toContain('Cancel order');
    expect(text).toContain('Reject');
    expect(fixture.nativeElement.querySelectorAll('.actions .btn.danger-outline')).toHaveLength(1);
  });

  it('shows unassign, reject, and execution for ASSIGNED order owned by current trader', async () => {
    getOrderDetails.mockReturnValue(
      of(
        stubDetails({
          status: OrderStatus.ASSIGNED,
          assignedTraderId: 'trader-self',
          counterparty: 'QNB',
          institutionCode: 'QNB-01',
        })
      )
    );
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('Unassign');
    expect(text).toContain('Reject');
    expect(text).toContain('Record execution');
    expect(text).toContain('QNB');
    expect(text).toContain('QNB-01');
    expect(fixture.nativeElement.querySelectorAll('.actions .btn.danger-outline')).toHaveLength(1);
    expect(fixture.nativeElement.querySelector('mmx-order-execution-form')).toBeTruthy();
  });

  it('execute calls API with rate-only body', async () => {
    getOrderDetails.mockReturnValue(
      of(
        stubDetails({
          status: OrderStatus.ASSIGNED,
          assignedTraderId: 'trader-self',
          counterparty: 'QNB',
          institutionCode: 'QNB-01',
          orderType: OrderType.ON_CALL,
          tenor: null,
          noticePeriod: '48H',
        })
      )
    );
    executeOrder.mockReturnValue(
      of(
        stubDetails({
          status: OrderStatus.EXECUTED,
          executedRate: 2.2,
          counterparty: 'QNB',
          institutionCode: 'QNB-01',
        })
      )
    );
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const form = fixture.debugElement.query(
      (el) => el.name === 'mmx-order-execution-form'
    )?.componentInstance as { onSubmit: () => void; rateModel: string } | undefined;
    expect(form).toBeTruthy();
    form!.rateModel = '2.2';
    form!.onSubmit();

    expect(executeOrder).toHaveBeenCalledWith('order-fixture-1', 'trader-self', {
      executedRate: 2.2,
    });
  });

  it('does not show reject for ASSIGNED order owned by another trader', async () => {
    getOrderDetails.mockReturnValue(
      of(
        stubDetails({
          status: OrderStatus.ASSIGNED,
          assignedTraderId: 'someone-else',
        })
      )
    );
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(fixture.nativeElement.textContent).toContain('Unassign');
    expect(fixture.nativeElement.querySelector('.actions .btn.danger-outline')).toBeNull();
    expect(fixture.nativeElement.textContent).not.toContain('Record execution');
    expect(fixture.nativeElement.textContent).not.toContain('Execute order');
  });

  it('hides receive and assignment actions for EXECUTED', async () => {
    getOrderDetails.mockReturnValue(
      of(
        stubDetails({
          status: OrderStatus.EXECUTED,
          assignedTraderId: 'trader-self',
          executedRate: 3.4,
          counterparty: 'BankCo',
          dealingReference: 'DR-1',
          generatedContractNumber: 'CN-9',
          executionTime: '2026-05-03T12:00:00Z',
        })
      )
    );
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();

    const text = fixture.nativeElement.textContent as string;
    expect(text).toContain('EXECUTED');
    expect(text).not.toContain('Assign to me');
    expect(text).not.toContain('Record execution');
  });

  describe('rejection origin', () => {
    function entry(label: string): HTMLElement | null {
      const dts = Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('dt'));
      const dt = dts.find((d) => d.textContent?.trim() === label);
      return (dt?.nextElementSibling as HTMLElement | null) ?? null;
    }

    async function open(role: 'TRADER' | 'CLIENT_REPRESENTATIVE', overrides: Partial<OrderDetails>) {
      scopeRole.set(role);
      getOrderDetails.mockReturnValue(of(stubDetails(overrides)));
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
    }

    it('shows "Refused by hub trader" to a ClientRepresentative, just above the reason', async () => {
      await open('CLIENT_REPRESENTATIVE', {
        status: OrderStatus.REJECTED,
        rejectionOrigin: 'TRADER',
        rejectionReason: 'Desk declined',
      });
      const dd = entry('Rejection origin');
      expect(dd?.textContent?.trim()).toBe('Refused by hub trader');
      expect(dd?.nextElementSibling?.textContent?.trim()).toBe('Rejection reason');
      expect(entry('Rejection reason')?.textContent?.trim()).toBe('Desk declined');
    });

    it('shows "Routing failed" for a ROUTING_FAILURE reject', async () => {
      await open('CLIENT_REPRESENTATIVE', {
        status: OrderStatus.REJECTED,
        rejectionOrigin: 'ROUTING_FAILURE',
        rejectionReason: 'Routing failure: no grant',
      });
      expect(entry('Rejection origin')?.textContent?.trim()).toBe('Routing failed');
      expect(entry('Rejection reason')?.textContent?.trim()).toBe('Routing failure: no grant');
    });

    it('shows "Origin not recorded" when the origin is null', async () => {
      await open('CLIENT_REPRESENTATIVE', {
        status: OrderStatus.REJECTED,
        rejectionOrigin: null,
        rejectionReason: 'Old reject',
      });
      expect(entry('Rejection origin')?.textContent?.trim()).toBe('Origin not recorded');
      expect(entry('Rejection reason')?.textContent?.trim()).toBe('Old reject');
    });

    it('shows the origin even when the reason is empty', async () => {
      await open('CLIENT_REPRESENTATIVE', {
        status: OrderStatus.REJECTED,
        rejectionOrigin: 'TRADER',
        rejectionReason: null,
      });
      expect(entry('Rejection origin')?.textContent?.trim()).toBe('Refused by hub trader');
      expect(entry('Rejection reason')).toBeNull();
    });

    it('shows no origin entry on a ROUTED order', async () => {
      await open('CLIENT_REPRESENTATIVE', { status: OrderStatus.ROUTED, rejectionOrigin: 'TRADER' });
      expect(entry('Rejection origin')).toBeNull();
    });

    it('does not show the origin entry to a Trader, who still sees the reason', async () => {
      await open('TRADER', {
        status: OrderStatus.REJECTED,
        rejectionOrigin: 'TRADER',
        rejectionReason: 'Desk declined',
      });
      expect(entry('Rejection origin')).toBeNull();
      expect(entry('Rejection reason')?.textContent?.trim()).toBe('Desk declined');
    });
  });

  describe('awaiting the hub', () => {
    const NOW = Date.parse('2026-05-03T12:00:00Z');
    const waiting = (seconds: number): Partial<OrderDetails> => ({
      status: OrderStatus.ROUTED,
      awaitingHubSince: new Date(NOW - seconds * 1000).toISOString(),
      hubResponseOverdueAfter: 'PT5M',
    });

    beforeEach(() => {
      // Rebuild the component so that its ticker is created on the fake clock.
      fixture.destroy();
      vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
      vi.setSystemTime(NOW);
      fixture = TestBed.createComponent(OrderDetailsComponent);
    });

    afterEach(() => vi.useRealTimers());

    function open(role: 'TRADER' | 'CLIENT_REPRESENTATIVE', overrides: Partial<OrderDetails>) {
      scopeRole.set(role);
      getOrderDetails.mockReturnValue(of(stubDetails(overrides)));
      fixture.detectChanges();
    }

    function entry(): string | null {
      const dts = Array.from((fixture.nativeElement as HTMLElement).querySelectorAll('dt'));
      const dt = dts.find((d) => d.textContent?.trim() === 'Awaiting hub');
      return dt?.nextElementSibling?.textContent?.replace(/\s+/g, ' ').trim() ?? null;
    }

    function advance(ms: number) {
      vi.advanceTimersByTime(ms);
      fixture.detectChanges();
    }

    it('shows a ClientRepresentative the wait of a ROUTED order, first under the status', () => {
      open('CLIENT_REPRESENTATIVE', waiting(47));
      expect(entry()).toBe('47s');
      const first = (fixture.nativeElement as HTMLElement).querySelector('dl dt');
      expect(first?.textContent?.trim()).toBe('Awaiting hub');
    });

    it('advances the wait and marks it overdue without a refresh', () => {
      open('CLIENT_REPRESENTATIVE', waiting(4 * 60 + 30));
      expect(entry()).toBe('4m');
      advance(30_000);
      expect(entry()).toBe('5m');
      advance(30_000);
      expect(entry()).toBe('5m Overdue');
    });

    it('measures the wait from the time the order arrives', () => {
      vi.setSystemTime(NOW + 20_000);
      open('CLIENT_REPRESENTATIVE', waiting(50));
      expect(entry()).toBe('1m');
    });

    it('stops its ticker on destroy', () => {
      open('CLIENT_REPRESENTATIVE', waiting(10));
      expect(vi.getTimerCount()).toBe(1);
      fixture.destroy();
      expect(vi.getTimerCount()).toBe(0);
    });

    it('shows no wait for an EXECUTED order', () => {
      open('CLIENT_REPRESENTATIVE', { status: OrderStatus.EXECUTED });
      expect(entry()).toBeNull();
    });

    it('never shows the wait to a Trader', () => {
      open('TRADER', waiting(600));
      expect(entry()).toBeNull();
    });
  });
});
