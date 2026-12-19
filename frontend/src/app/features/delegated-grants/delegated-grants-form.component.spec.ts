import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, provideRouter, Router } from '@angular/router';
import { HttpClientTestingModule, HttpTestingController } from '@angular/common/http/testing';
import { TraderContextService } from '../../core/trader/trader-context.service';
import { DelegatedGrantsFormComponent } from './delegated-grants-form.component';

describe('DelegatedGrantsFormComponent', () => {
  let httpMock: HttpTestingController;
  let fixture: ComponentFixture<DelegatedGrantsFormComponent>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [DelegatedGrantsFormComponent, HttpClientTestingModule],
      providers: [
        provideRouter([]),
        {
          provide: TraderContextService,
          useValue: {
            userId: signal('demo-trader'),
            isTrader: () => true,
            isClientRepresentative: () => false,
          },
        },
      ],
    }).compileComponents();

    httpMock = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(DelegatedGrantsFormComponent);
    const router = TestBed.inject(Router);
    vi.spyOn(router, 'navigate').mockResolvedValue(true);
  });

  afterEach(() => {
    httpMock.verify();
  });

  const TRADING_CLIENTS = [
    { legalEntityCode: 'CGD', organisationCode: 'CGEG' },
    { legalEntityCode: 'PAR', organisationCode: 'LODH' },
  ];

  function flushTradingClients(): void {
    httpMock.expectOne('/api/v1/settings/delegated-grants/trading-clients').flush(TRADING_CLIENTS);
  }

  function chooseClient(code: string): void {
    const select = (fixture.nativeElement as HTMLElement).querySelector(
      'select[formControlName="clientLegalEntityCode"]'
    ) as HTMLSelectElement;
    select.value = code;
    select.dispatchEvent(new Event('change'));
    fixture.detectChanges();
  }

  it('bounds tenor toggles to hub managed currency on create', async () => {
    fixture.detectChanges();
    httpMock.expectOne('/api/v1/settings/institutions').flush([
      { institutionCode: 'BI-01', displayName: 'BankCo', active: true },
    ]);
    httpMock.expectOne('/api/v1/settings/currencies').flush([
      {
        code: 'EUR',
        active: true,
        minSubscriptionAmount: 1_000_000,
        minIncreaseDecreaseAmount: 250_000,
        enabledTenors: ['1M', '3M'],
        enabledNoticePeriods: ['24H'],
      },
    ]);
    flushTradingClients();
    await fixture.whenStable();
    fixture.detectChanges();

    fixture.componentInstance.form.patchValue({ currency: 'EUR' });
    fixture.componentInstance.onCurrencyChange();
    fixture.detectChanges();

    const el = fixture.nativeElement as HTMLElement;
    const checkboxes = el.querySelectorAll('fieldset input[type="checkbox"]') as NodeListOf<HTMLInputElement>;
    expect(checkboxes.length).toBe(3);
    expect([...checkboxes].every((c) => !c.disabled)).toBe(true);
    expect(el.textContent).not.toContain('6M');
  });

  it('creates a grant via API', async () => {
    fixture.detectChanges();
    httpMock.expectOne('/api/v1/settings/institutions').flush([
      { institutionCode: 'BI-01', displayName: 'BankCo', active: true },
    ]);
    httpMock.expectOne('/api/v1/settings/currencies').flush([
      {
        code: 'EUR',
        active: true,
        minSubscriptionAmount: 1_000_000,
        minIncreaseDecreaseAmount: 250_000,
        enabledTenors: ['3M'],
        enabledNoticePeriods: ['24H'],
      },
    ]);
    flushTradingClients();
    await fixture.whenStable();
    fixture.detectChanges();

    fixture.componentInstance.form.patchValue({
      hubInstitutionCode: 'BI-01',
      currency: 'EUR',
    });
    chooseClient('CGD');
    fixture.componentInstance.onCurrencyChange();
    fixture.componentInstance.toggleTenor('3M', true);
    fixture.componentInstance.save();

    const createReq = httpMock.expectOne('/api/v1/settings/delegated-grants');
    expect(createReq.request.method).toBe('POST');
    expect(createReq.request.body.enabledTenors).toEqual(['3M']);
    expect(createReq.request.body.clientLegalEntityCode).toBe('CGD');
    createReq.flush({
      hubInstitutionCode: 'BI-01',
      clientLegalEntityCode: 'CGD',
      currency: 'EUR',
      enabledTenors: ['3M'],
      enabledNoticePeriods: [],
      active: true,
    });
  });

  it('offers only the hub trading clients from the API, with nothing pre-selected', async () => {
    fixture.detectChanges();
    httpMock.expectOne('/api/v1/settings/institutions').flush([]);
    httpMock.expectOne('/api/v1/settings/currencies').flush([]);
    flushTradingClients();
    await fixture.whenStable();
    fixture.detectChanges();

    const select = (fixture.nativeElement as HTMLElement).querySelector(
      'select[formControlName="clientLegalEntityCode"]'
    ) as HTMLSelectElement;
    const options = [...select.options];
    expect(options.map((o) => o.value)).toEqual(['', 'CGD', 'PAR']);
    expect(options[0].disabled).toBe(true);
    expect(options[1].textContent).toContain('CGEG');
    expect(options[2].textContent).toContain('LODH');
    expect(select.textContent).not.toContain('SIN');
    expect(fixture.componentInstance.form.value.clientLegalEntityCode).toBe('');
    expect(fixture.componentInstance.form.controls.clientLegalEntityCode.invalid).toBe(true);
  });

  it('cannot be saved until a client is chosen, even with everything else filled', async () => {
    fixture.detectChanges();
    httpMock.expectOne('/api/v1/settings/institutions').flush([
      { institutionCode: 'BI-01', displayName: 'BankCo', active: true },
    ]);
    httpMock.expectOne('/api/v1/settings/currencies').flush([
      {
        code: 'EUR',
        active: true,
        minSubscriptionAmount: 1_000_000,
        minIncreaseDecreaseAmount: 250_000,
        enabledTenors: ['3M'],
        enabledNoticePeriods: [],
      },
    ]);
    flushTradingClients();
    await fixture.whenStable();
    fixture.detectChanges();

    fixture.componentInstance.form.patchValue({ hubInstitutionCode: 'BI-01', currency: 'EUR' });
    fixture.componentInstance.onCurrencyChange();
    fixture.componentInstance.toggleTenor('3M', true);
    fixture.detectChanges();

    const save = (fixture.nativeElement as HTMLElement).querySelector(
      'button[type="submit"]'
    ) as HTMLButtonElement;
    expect(fixture.componentInstance.form.value.clientLegalEntityCode).toBe('');
    expect(save.disabled).toBe(true);

    chooseClient('CGD');
    expect(save.disabled).toBe(false);
  });

  it('does not load or offer trading clients in edit mode', async () => {
    const route = TestBed.inject(ActivatedRoute);
    Object.defineProperty(route, 'snapshot', {
      value: {
        paramMap: convertToParamMap({
          hubInstitutionCode: 'BI-01',
          clientLegalEntityCode: 'CGD',
          currency: 'EUR',
        }),
      },
    });
    fixture.detectChanges();
    httpMock.expectOne('/api/v1/settings/currencies').flush([]);
    httpMock.expectOne('/api/v1/settings/delegated-grants').flush([
      {
        hubInstitutionCode: 'BI-01',
        clientLegalEntityCode: 'CGD',
        currency: 'EUR',
        enabledTenors: ['3M'],
        enabledNoticePeriods: [],
        active: true,
      },
    ]);
    await fixture.whenStable();
    fixture.detectChanges();

    httpMock.expectNone('/api/v1/settings/delegated-grants/trading-clients');
    const el = fixture.nativeElement as HTMLElement;
    expect(el.querySelector('select[formControlName="clientLegalEntityCode"]')).toBeNull();
    expect(el.textContent).toContain('BI-01 · CGD · EUR');
  });

  it('enables Save in edit mode and PATCHes the changed toggles', async () => {
    const route = TestBed.inject(ActivatedRoute);
    Object.defineProperty(route, 'snapshot', {
      value: {
        paramMap: convertToParamMap({
          hubInstitutionCode: 'BI-01',
          clientLegalEntityCode: 'CGD',
          currency: 'EUR',
        }),
      },
    });
    fixture.detectChanges();
    httpMock.expectOne('/api/v1/settings/currencies').flush([
      {
        code: 'EUR',
        active: true,
        enabledTenors: ['3M', '6M'],
        enabledNoticePeriods: [],
      },
    ]);
    httpMock.expectOne('/api/v1/settings/delegated-grants').flush([
      {
        hubInstitutionCode: 'BI-01',
        clientLegalEntityCode: 'CGD',
        currency: 'EUR',
        enabledTenors: ['3M'],
        enabledNoticePeriods: [],
        active: true,
      },
    ]);
    await fixture.whenStable();
    fixture.componentInstance.toggleTenor('6M', true);
    fixture.detectChanges();

    const save = (fixture.nativeElement as HTMLElement).querySelector(
      'button[type="submit"]'
    ) as HTMLButtonElement;
    expect(save.disabled).toBe(false);

    save.click();
    const req = httpMock.expectOne('/api/v1/settings/delegated-grants/BI-01/CGD/EUR');
    expect(req.request.method).toBe('PATCH');
    expect(req.request.body).toEqual({ enabledTenors: ['3M', '6M'], enabledNoticePeriods: [] });
    req.flush({});
  });
});
