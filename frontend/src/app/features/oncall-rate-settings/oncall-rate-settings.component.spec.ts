import { signal, WritableSignal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting, HttpTestingController } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { OnCallRateSettingsComponent } from './oncall-rate-settings.component';
import { TraderContextService } from '../../core/trader/trader-context.service';
import type { OnCallRateSegment } from '../../core/api/oncall-rate-settings-api.service';
import type { Institution } from '../../core/api/institution-settings-api.service';
import type { ManagedCurrency } from '../../core/api/currency-settings-api.service';
import { OPEN_END_SENTINEL } from './group-oncall-rate-segments-for-review';

const CURRENCIES_URL = '/api/v1/settings/currencies';

function currency(code: string, active = true): ManagedCurrency {
  return {
    code,
    active,
    minSubscriptionAmount: 1000,
    minIncreaseDecreaseAmount: 100,
    enabledTenors: [],
    enabledNoticePeriods: ['24H'],
  };
}

const CURRENCIES: ManagedCurrency[] = [
  currency('USD'),
  currency('JPY', false),
  currency('EUR'),
  { ...currency('CHF'), enabledNoticePeriods: [] },
];

function currencySelect(root: HTMLElement): HTMLSelectElement {
  return root.querySelector('select[name="currency"]') as HTMLSelectElement;
}

function offeredCurrencies(root: HTMLElement): string[] {
  return [...currencySelect(root).options].filter((o) => !o.disabled).map((o) => o.value);
}

describe('OnCallRateSettingsComponent', () => {
  let fixture: ComponentFixture<OnCallRateSettingsComponent>;
  let http: HttpTestingController;
  let isTrader: WritableSignal<boolean>;

  const HSBC: Institution = { institutionCode: 'HSBC-01', displayName: 'HSBC', active: true, closedToNewBusiness: false };
  const CITI: Institution = { institutionCode: 'CITI-01', displayName: 'Citi', active: true, closedToNewBusiness: false };

  const pendingSegment: OnCallRateSegment = {
    segmentId: '11111111-1111-1111-1111-111111111111',
    institutionCode: 'HSBC-01',
    currency: 'EUR',
    noticePeriod: '24H',
    rate: 3.25,
    valueDate: '2026-05-31',
    endDate: OPEN_END_SENTINEL,
    status: 'PENDING_CONFIRMATION',
  };

  const validSegment: OnCallRateSegment = {
    segmentId: '22222222-2222-2222-2222-222222222222',
    institutionCode: 'HSBC-01',
    currency: 'USD',
    noticePeriod: '48H',
    rate: 4.1,
    valueDate: '2026-04-01',
    endDate: OPEN_END_SENTINEL,
    status: 'VALID',
  };

  const canceledSegment: OnCallRateSegment = {
    segmentId: '33333333-3333-3333-3333-333333333333',
    institutionCode: 'HSBC-01',
    currency: 'EUR',
    noticePeriod: '48H',
    rate: 2,
    valueDate: '2026-01-01',
    endDate: OPEN_END_SENTINEL,
    status: 'CANCELED',
  };

  beforeEach(async () => {
    isTrader = signal(true);
    await TestBed.configureTestingModule({
      imports: [OnCallRateSettingsComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        {
          provide: TraderContextService,
          useValue: {
            traderId: () => 'trader-test',
            isTrader: () => isTrader(),
            isClientRepresentative: () => false,
          },
        },
      ],
    }).compileComponents();

    http = TestBed.inject(HttpTestingController);
    openPage();
    flushCurrencies(CURRENCIES);
  });

  afterEach(() => {
    http.verify();
  });

  /** Opens the page with the currency list still pending. */
  function openPage(): void {
    fixture = TestBed.createComponent(OnCallRateSettingsComponent);
    fixture.detectChanges();
    flushInstitutions([HSBC]);
    flushSegments([]);
  }

  function flushInstitutions(list: Institution[]): void {
    http.match((r) => r.url === '/api/v1/settings/institutions').forEach((r) => r.flush(list));
  }

  function flushSegments(list: OnCallRateSegment[]): void {
    http
      .match((r) => r.url.includes('/oncall-rates') && r.method === 'GET')
      .forEach((r) => r.flush(list));
  }

  function flushCurrencies(list: ManagedCurrency[]): void {
    http.match((r) => r.url === CURRENCIES_URL).forEach((r) => r.flush(list));
  }

  /** NgModel writes to the DOM asynchronously, so settle before reading the form. */
  async function settle(): Promise<void> {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  function addButton(): HTMLButtonElement {
    return fixture.nativeElement.querySelector('form button[type="submit"]');
  }

  function selectedCurrencyText(): string {
    return currencySelect(fixture.nativeElement).selectedOptions[0]?.textContent?.trim() ?? '';
  }

  async function chooseCurrency(code: string): Promise<void> {
    const select = currencySelect(fixture.nativeElement);
    select.value = code;
    select.dispatchEvent(new Event('change'));
    await settle();
  }

  async function enterRateAndValueDate(): Promise<void> {
    for (const [name, value] of [
      ['rate', '3.5'],
      ['valueDate', '2026-06-01'],
    ]) {
      const input = fixture.nativeElement.querySelector(`input[name="${name}"]`) as HTMLInputElement;
      input.value = value;
      input.dispatchEvent(new Event('input'));
    }
    await settle();
  }

  function reviewTree(): HTMLElement {
    return fixture.nativeElement.querySelector('[data-testid="oncall-rates-review-tree"]');
  }

  async function expandCurvePoint(label: string): Promise<void> {
    const details = [...reviewTree().querySelectorAll('details')].find(
      (d) => d.querySelector('.settings-review-tree__curve-point-label')?.textContent?.trim() === label
    ) as HTMLDetailsElement;
    details.open = true;
    details.dispatchEvent(new Event('toggle'));
    // The DOM also queues its own toggle event; let it fire before the test goes on.
    await new Promise((resolve) => setTimeout(resolve));
    await settle();
  }

  function noticePeriodValue(): string {
    return (fixture.nativeElement.querySelector('select[name="noticePeriod"]') as HTMLSelectElement)
      .value;
  }

  function loadSegmentsForTree(segments: OnCallRateSegment[]): void {
    fixture.componentInstance.segments.set(segments);
    fixture.componentInstance.loading.set(false);
    fixture.detectChanges();
  }

  it('renders curve-point review tree instead of flat mmx-table', () => {
    loadSegmentsForTree([pendingSegment, validSegment]);
    expect(reviewTree()).toBeTruthy();
    expect(fixture.nativeElement.querySelector('.settings-table-wrap table.mmx-table')).toBeNull();
    expect(fixture.nativeElement.querySelectorAll('.settings-review-tree__curve-point').length).toBe(2);
  });

  it('omits canceled segments from the review tree', () => {
    loadSegmentsForTree([pendingSegment, canceledSegment]);
    const treeText = reviewTree().textContent ?? '';
    expect(treeText).toContain('EUR · 24H');
    expect(treeText).not.toContain('EUR · 48H');
  });

  it('shows current rate summary on collapsed curve-point headers', () => {
    loadSegmentsForTree([pendingSegment, validSegment]);
    const summaries = [
      ...fixture.nativeElement.querySelectorAll('.settings-review-tree__curve-point > summary'),
    ];
    expect(summaries[0].textContent).toContain('3.2500');
    expect(summaries[0].textContent).toContain('Pending confirmation');
    expect(summaries[1].textContent).toContain('4.1000');
    expect(summaries[1].textContent).toContain('Valid');
  });

  it('starts with review tree collapsed on load', () => {
    loadSegmentsForTree([pendingSegment]);
    const details = reviewTree().querySelector(
      '.settings-review-tree__curve-point'
    ) as HTMLDetailsElement;
    expect(details.open).toBe(false);
  });

  it('expand all opens every curve point; collapse all closes them', () => {
    loadSegmentsForTree([pendingSegment, validSegment]);
    const buttons = [
      ...fixture.nativeElement.querySelectorAll('.settings-review-tree__toolbar button'),
    ] as HTMLButtonElement[];
    buttons[0].click();
    fixture.detectChanges();

    const openNodes = reviewTree().querySelectorAll(
      '.settings-review-tree__curve-point'
    ) as NodeListOf<HTMLDetailsElement>;
    expect([...openNodes].every((n) => n.open)).toBe(true);
    expect(reviewTree().textContent).toContain('2026-05-31');

    buttons[1].click();
    fixture.detectChanges();
    expect([...openNodes].every((n) => n.open)).toBe(false);
  });

  it('changing institution resets review tree to collapsed', () => {
    loadSegmentsForTree([pendingSegment]);
    const expandBtn = fixture.nativeElement.querySelector(
      '.settings-review-tree__toolbar button'
    ) as HTMLButtonElement;
    expandBtn.click();
    fixture.detectChanges();

    fixture.componentInstance.onInstitutionChange(CITI.institutionCode);
    const loadReq = http.expectOne('/api/v1/settings/institutions/CITI-01/oncall-rates');
    loadReq.flush([validSegment]);
    fixture.detectChanges();

    const details = reviewTree().querySelector(
      '.settings-review-tree__curve-point'
    ) as HTMLDetailsElement;
    expect(details.open).toBe(false);
    expect(
      fixture.componentInstance.isCurvePointSelected('EUR', '24H')
    ).toBe(false);
  });

  it('expanding a curve point syncs add form and applies selected highlight', async () => {
    loadSegmentsForTree([pendingSegment, validSegment]);

    await expandCurvePoint('USD · 48H');

    const selected = reviewTree().querySelectorAll('.settings-review-tree__curve-point--selected');
    expect(selected.length).toBe(1);
    expect(selected[0].textContent).toContain('USD · 48H');
    expect(currencySelect(fixture.nativeElement).value).toBe('USD');
    expect(noticePeriodValue()).toBe('48H');

    await expandCurvePoint('EUR · 24H');

    expect(currencySelect(fixture.nativeElement).value).toBe('EUR');
    expect(noticePeriodValue()).toBe('24H');
  });

  it.each([
    ['inactive', CURRENCIES],
    ['no longer listed', CURRENCIES.filter((c) => c.code !== 'JPY')],
  ])(
    'shows a curve point currency that is %s as not active until an offered one is chosen',
    async (_case, list) => {
      openPage();
      flushCurrencies(list);
      loadSegmentsForTree([{ ...pendingSegment, currency: 'JPY' }]);
      await settle();
      await enterRateAndValueDate();
      await chooseCurrency('USD');

      await expandCurvePoint('JPY · 24H');

      expect(selectedCurrencyText()).toBe('JPY — not active');
      expect(offeredCurrencies(fixture.nativeElement)).toEqual(['CHF', 'EUR', 'USD']);
      expect(addButton().disabled).toBe(true);
      fixture.nativeElement.querySelector('form').dispatchEvent(new Event('submit'));
      http.expectNone((r) => r.method === 'POST');

      await chooseCurrency('USD');
      expect(addButton().disabled).toBe(false);
      addButton().click();
      const req = http.expectOne((r) => r.method === 'POST');
      expect(req.request.body.currency).toBe('USD');
      req.flush(validSegment);
      flushSegments([validSegment]);
    }
  );

  it('keeps a curve point opened before the currencies have loaded', async () => {
    openPage();
    loadSegmentsForTree([validSegment]);
    await expandCurvePoint('USD · 48H');

    flushCurrencies(CURRENCIES);
    await settle();

    expect(selectedCurrencyText()).toBe('USD');
    expect(noticePeriodValue()).toBe('48H');
  });

  it('displays sentinel end date as Open in segment rows', () => {
    loadSegmentsForTree([pendingSegment]);
    const expandBtn = fixture.nativeElement.querySelector(
      '.settings-review-tree__toolbar button'
    ) as HTMLButtonElement;
    expandBtn.click();
    fixture.detectChanges();

    const rowText = reviewTree().querySelector('.settings-review-tree__segment-table tbody')?.textContent ?? '';
    expect(rowText).toContain('Open');
    expect(rowText).not.toContain(OPEN_END_SENTINEL);
  });

  it('renders pending confirmation status badge in expanded segment row', () => {
    loadSegmentsForTree([pendingSegment]);
    const expandBtn = fixture.nativeElement.querySelector(
      '.settings-review-tree__toolbar button'
    ) as HTMLButtonElement;
    expandBtn.click();
    fixture.detectChanges();

    const el: HTMLElement = fixture.nativeElement;
    expect(el.textContent).toContain('Pending confirmation');
    expect(el.querySelector('.status-badge--pending')).toBeTruthy();
  });

  it('offers only the active managed currencies, in code order, with no free text', async () => {
    await settle();

    expect(offeredCurrencies(fixture.nativeElement)).toEqual(['CHF', 'EUR', 'USD']);
    expect(fixture.nativeElement.querySelector('input[name="currency"]')).toBeNull();
  });

  it('preselects no currency and keeps Add rate unavailable', async () => {
    await settle();
    await enterRateAndValueDate();

    expect(addButton().disabled).toBe(true);
    expect(selectedCurrencyText()).toBe('Select…');
  });

  it('adds a rate via API', async () => {
    await settle();
    await enterRateAndValueDate();
    await chooseCurrency('USD');
    expect(addButton().disabled).toBe(false);
    addButton().click();

    const req = http.expectOne('/api/v1/settings/institutions/HSBC-01/oncall-rates');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({
      currency: 'USD',
      noticePeriod: '24H',
      rate: 3.5,
      valueDate: '2026-06-01',
    });
    req.flush({ ...pendingSegment, currency: 'USD', rate: 3.5, valueDate: '2026-06-01' });

    const reload = http.expectOne('/api/v1/settings/institutions/HSBC-01/oncall-rates');
    reload.flush([{ ...pendingSegment, currency: 'USD', rate: 3.5, valueDate: '2026-06-01' }]);
    await settle();
    expect(fixture.nativeElement.textContent).toContain('awaiting back-office confirmation');
  });

  it('keeps the chosen currency after an add and after an institution change', async () => {
    await settle();
    await enterRateAndValueDate();
    await chooseCurrency('USD');
    addButton().click();
    http.expectOne('/api/v1/settings/institutions/HSBC-01/oncall-rates').flush(validSegment);
    flushSegments([validSegment]);
    await settle();
    expect(currencySelect(fixture.nativeElement).value).toBe('USD');

    fixture.componentInstance.onInstitutionChange(CITI.institutionCode);
    flushSegments([]);
    await settle();
    expect(currencySelect(fixture.nativeElement).value).toBe('USD');
  });

  function addCard(): HTMLElement {
    return fixture.nativeElement.querySelector('section[aria-labelledby="add-heading"]');
  }

  async function expectNoCurrencyCanBeChosen(): Promise<void> {
    await enterRateAndValueDate();
    expect(currencySelect(fixture.nativeElement).disabled).toBe(true);
    expect(addButton().disabled).toBe(true);
    expect(reviewTree()).toBeTruthy();
  }

  it('says that currencies are loading', async () => {
    openPage();
    http.expectOne(CURRENCIES_URL); // left unanswered: the list stays loading
    loadSegmentsForTree([pendingSegment]);
    await expandCurvePoint('EUR · 24H');

    expect(addCard().textContent).toContain('Loading currencies…');
    expect(addCard().textContent).not.toContain('not active');
    await expectNoCurrencyCanBeChosen();
  });

  it('shows why currencies failed to load and keeps the curves usable', async () => {
    openPage();
    loadSegmentsForTree([pendingSegment]);
    http
      .expectOne(CURRENCIES_URL)
      .flush(
        { error: 'HUB_REFERENCE_DATA_UNAVAILABLE', message: 'Hub unavailable' },
        { status: 503, statusText: 'Service Unavailable' }
      );
    await settle();

    expect(addCard().querySelector('[role="alert"]')?.textContent ?? '').toContain('Hub unavailable');
    expect(addCard().textContent).not.toContain('Loading currencies…');
    await expectNoCurrencyCanBeChosen();

    const cancel = [...reviewTree().querySelectorAll('button')].find(
      (b) => b.textContent?.trim() === 'Cancel'
    ) as HTMLButtonElement;
    cancel.click();
    http.expectOne((r) => r.url.endsWith('/cancel')).flush({ ...pendingSegment, status: 'CANCELED' });
    flushSegments([]);

    fixture.componentInstance.onInstitutionChange(CITI.institutionCode);
    flushSegments([validSegment]);
    await settle();
    expect(addCard().querySelector('[role="alert"]')?.textContent ?? '').toContain('Hub unavailable');
    expect(reviewTree().textContent).toContain('USD · 48H');
  });

  it('offers no earlier list while the currencies are requested again, nor after that fails', async () => {
    await settle();
    await enterRateAndValueDate();
    await chooseCurrency('USD');
    loadSegmentsForTree([pendingSegment]);

    isTrader.set(false);
    fixture.detectChanges();
    isTrader.set(true);
    await settle();

    expect(addCard().textContent).toContain('Loading currencies…');
    await expectNoCurrencyCanBeChosen();

    http.expectOne(CURRENCIES_URL).flush(null, { status: 503, statusText: 'Service Unavailable' });
    await settle();

    expect(addCard().querySelector('[role="alert"]')).not.toBeNull();
    await expectNoCurrencyCanBeChosen();
  });

  it.each([
    ['empty', []],
    ['only inactive', [currency('JPY', false)]],
  ])('says there is no active managed currency when the list is %s', async (_case, list) => {
    openPage();
    flushCurrencies(list);
    loadSegmentsForTree([pendingSegment]);
    await settle();

    expect(addCard().textContent).toContain('No active managed currency');
    expect(addCard().querySelector('a[href="/settings/currencies"]')).not.toBeNull();
    await expectNoCurrencyCanBeChosen();
  });

  it('cancels a pending segment', () => {
    loadSegmentsForTree([pendingSegment]);
    const expandBtn = fixture.nativeElement.querySelector(
      '.settings-review-tree__toolbar button'
    ) as HTMLButtonElement;
    expandBtn.click();
    fixture.detectChanges();

    fixture.componentInstance.cancelSegment(pendingSegment);

    const cancelReq = http.expectOne(
      '/api/v1/settings/institutions/HSBC-01/oncall-rates/11111111-1111-1111-1111-111111111111/cancel'
    );
    expect(cancelReq.request.method).toBe('POST');
    cancelReq.flush({ ...pendingSegment, status: 'CANCELED' });

    const reload = http.expectOne('/api/v1/settings/institutions/HSBC-01/oncall-rates');
    reload.flush([]);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Pending rate canceled');
  });
});

describe('OnCallRateSettingsComponent ClientRepresentative', () => {
  async function openPageWithScope(isTrader: () => boolean, segments: OnCallRateSegment[] = []) {
    await TestBed.configureTestingModule({
      imports: [OnCallRateSettingsComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        {
          provide: TraderContextService,
          useValue: {
            traderId: () => 'trader-test',
            isTrader,
            isClientRepresentative: () => !isTrader(),
          },
        },
      ],
    }).compileComponents();

    const http = TestBed.inject(HttpTestingController);
    const fixture = TestBed.createComponent(OnCallRateSettingsComponent);
    fixture.detectChanges();
    http
      .expectOne('/api/v1/settings/institutions')
      .flush([{ institutionCode: 'HSBC-01', displayName: 'HSBC', active: true, closedToNewBusiness: false }]);
    http.expectOne('/api/v1/settings/institutions/HSBC-01/oncall-rates').flush(segments);
    await fixture.whenStable();
    return { http, fixture };
  }

  it('drops an earlier load error when the currencies are requested again', async () => {
    const isTrader = signal(true);
    const { http, fixture } = await openPageWithScope(() => isTrader());
    http.expectOne(CURRENCIES_URL).flush(null, { status: 503, statusText: 'Service Unavailable' });

    isTrader.set(false);
    fixture.detectChanges();
    isTrader.set(true);
    fixture.detectChanges();
    http.expectOne(CURRENCIES_URL).flush(CURRENCIES);
    await fixture.whenStable();
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('[role="alert"]')).toBeNull();
    http.verify();
  });

  it('requests currencies only once the open page becomes a Trader scope', async () => {
    const isTrader = signal(false);
    const { http, fixture } = await openPageWithScope(() => isTrader());
    http.expectNone(CURRENCIES_URL);

    isTrader.set(true);
    fixture.detectChanges();
    const requests = http.match(CURRENCIES_URL);
    expect(requests.length).toBe(1);
    requests[0].flush(CURRENCIES);
    await fixture.whenStable();
    fixture.detectChanges();

    expect(offeredCurrencies(fixture.nativeElement)).toEqual(['CHF', 'EUR', 'USD']);
    http.verify();
  });

  it('does not request the currencies again when an unchanged Trader role is re-bound', async () => {
    const scope = signal({ role: 'TRADER' });
    const { http, fixture } = await openPageWithScope(() => scope().role === 'TRADER');
    http.expectOne(CURRENCIES_URL).flush(CURRENCIES);

    scope.set({ role: 'TRADER' });
    fixture.detectChanges();

    http.expectNone(CURRENCIES_URL);
    http.verify();
  });

  it('hides add and cancel controls for ClientRepresentative', async () => {
    const pendingSegment: OnCallRateSegment = {
      segmentId: '11111111-1111-1111-1111-111111111111',
      institutionCode: 'HSBC-01',
      currency: 'EUR',
      noticePeriod: '24H',
      rate: 3.25,
      valueDate: '2026-05-31',
      endDate: OPEN_END_SENTINEL,
      status: 'PENDING_CONFIRMATION',
    };

    const { http: clientHttp, fixture: clientFixture } = await openPageWithScope(() => false, [pendingSegment]);
    clientFixture.detectChanges();

    const el = clientFixture.nativeElement as HTMLElement;
    expect(el.textContent).toContain('Read-only view');
    expect(el.textContent).not.toContain('Add rate');
    expect(el.querySelector('button.btn-primary')).toBeNull();
    clientHttp.verify();
  });
});
