import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { App } from './app';
import { routes } from './app.routes';
import { TraderContextService, type UserScope } from './core/trader/trader-context.service';

const TRADER: UserScope = { legalEntityCode: 'LOC', role: 'TRADER' };
const CLIENT_REP: UserScope = { legalEntityCode: 'PAR', role: 'CLIENT_REPRESENTATIVE' };

function scopesBody(active: UserScope) {
  return { heldScopes: [TRADER, CLIENT_REP], activeScope: active };
}

describe('App', () => {
  let httpMock: HttpTestingController;

  beforeEach(async () => {
    sessionStorage.clear();
    await TestBed.configureTestingModule({
      imports: [App],
      providers: [
        provideRouter(routes),
        provideHttpClient(),
        provideHttpClientTesting(),
        TraderContextService,
      ],
    }).compileComponents();
    httpMock = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    httpMock.match(() => true).forEach((req) => {
      if (req.cancelled) {
        return;
      }
      if (req.request.url === '/api/v1/session/scopes') {
        req.flush(scopesBody(TRADER));
      } else {
        req.flush({ content: [], totalElements: 0, page: 0, size: 20 });
      }
    });
    TestBed.resetTestingModule();
  });

  /** Creates the shell and answers its start-up scopes load with the given active scope. */
  function createFixture(active: UserScope = TRADER): ComponentFixture<App> {
    const fixture = TestBed.createComponent(App);
    fixture.detectChanges();
    httpMock.expectOne('/api/v1/session/scopes').flush(scopesBody(active));
    fixture.detectChanges();
    return fixture;
  }

  it('should create the app', () => {
    const fixture = createFixture();
    expect(fixture.componentInstance).toBeTruthy();
  });

  it('should show MMx brand', async () => {
    const fixture = createFixture();
    await fixture.whenStable();
    const compiled = fixture.nativeElement as HTMLElement;
    expect(compiled.querySelector('.name')?.textContent).toContain('MMx');
  });

  it('shows Desk and Settings links in header for Trader', async () => {
    const fixture = createFixture();
    await fixture.whenStable();
    const links = fixture.nativeElement.querySelectorAll('.header-link') as NodeListOf<HTMLAnchorElement>;
    expect(links.length).toBe(2);
    expect(links[0].textContent?.trim()).toBe('Desk');
    expect(links[1].textContent?.trim()).toBe('Settings');
    expect(links[1].getAttribute('href')).toContain('/settings');
  });

  it('loads held scopes on start and lists them in the switcher', async () => {
    const fixture = createFixture();
    await fixture.whenStable();
    fixture.detectChanges();
    const options = fixture.nativeElement.querySelectorAll(
      '[data-testid="scope-switcher"] option',
    ) as NodeListOf<HTMLOptionElement>;
    expect(Array.from(options).map((o) => o.value)).toEqual([
      'LOC:TRADER',
      'PAR:CLIENT_REPRESENTATIVE',
    ]);
  });

  it('reloads scopes when the user id changes on blur', async () => {
    const fixture = createFixture();
    const input = fixture.nativeElement.querySelector(
      '[data-testid="user-id-input"]',
    ) as HTMLInputElement;
    input.value = 'bob';
    input.dispatchEvent(new Event('blur'));
    const req = httpMock.expectOne('/api/v1/session/scopes');
    expect(req.request.headers.get('X-User-Id')).toBe('bob');
    req.flush(scopesBody(TRADER));
  });

  it('does not reload scopes when the user id is unchanged on blur', async () => {
    const fixture = createFixture();
    const input = fixture.nativeElement.querySelector(
      '[data-testid="user-id-input"]',
    ) as HTMLInputElement;
    input.dispatchEvent(new Event('blur'));
    httpMock.expectNone('/api/v1/session/scopes');
  });

  it('shows Orders and Settings, and no Desk, for ClientRepresentative', async () => {
    const fixture = createFixture(CLIENT_REP);
    await fixture.whenStable();
    const links = fixture.nativeElement.querySelectorAll('.header-link');
    expect(links.length).toBe(2);
    expect(links[0].textContent?.trim()).toBe('Orders');
    expect(links[0].getAttribute('href')).toContain('/client/orders');
    expect(links[1].textContent?.trim()).toBe('Settings');
  });

  it('marks Orders active on /client/orders and on an order opened from it', async () => {
    const fixture = createFixture(CLIENT_REP);
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/client/orders');
    fixture.detectChanges();
    let links = fixture.nativeElement.querySelectorAll('.header-link');
    expect(links[0].classList.contains('active')).toBe(true);
    await router.navigateByUrl('/orders/aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee');
    fixture.detectChanges();
    links = fixture.nativeElement.querySelectorAll('.header-link');
    expect(links[0].classList.contains('active')).toBe(true);
    expect(links[1].classList.contains('active')).toBe(false);
  });

  it('redirects ClientRepresentative from desk route to /client/orders', async () => {
    const fixture = createFixture(CLIENT_REP);
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/term/received');
    await fixture.whenStable();
    fixture.detectChanges();
    expect(router.url).toContain('/client/orders');
  });

  it('redirects ClientRepresentative from oncall desk route to /client/orders', async () => {
    const fixture = createFixture(CLIENT_REP);
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/oncall/assigned');
    await fixture.whenStable();
    fixture.detectChanges();
    expect(router.url).toContain('/client/orders');
  });

  it('moves a cached-Trader session off the desk when the server says ClientRepresentative', async () => {
    const fixture = TestBed.createComponent(App);
    const router = TestBed.inject(Router);
    fixture.detectChanges();
    await router.navigateByUrl('/oncall/received');
    httpMock.expectOne('/api/v1/session/scopes').flush(scopesBody(CLIENT_REP));
    await fixture.whenStable();
    fixture.detectChanges();
    expect(router.url).toContain('/client/orders');
  });

  it('redirects a Trader from /client/orders to the desk', async () => {
    const fixture = createFixture();
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/client/orders');
    await fixture.whenStable();
    expect(router.url).toContain('/oncall/received');
  });

  it('shows Desk link on settings route', async () => {
    const fixture = createFixture();
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/settings/currencies');
    fixture.detectChanges();
    await fixture.whenStable();
    const deskLink = fixture.nativeElement.querySelector('.header-link') as HTMLAnchorElement;
    expect(deskLink?.textContent?.trim()).toBe('Desk');
  });

  it('marks Settings active on settings route', async () => {
    const fixture = createFixture();
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/settings/currencies');
    fixture.detectChanges();
    const links = fixture.nativeElement.querySelectorAll('.header-link');
    expect(links[0].classList.contains('active')).toBe(false);
    expect(links[1].classList.contains('active')).toBe(true);
  });

  it('shows settings sub-nav on institutions route', async () => {
    const fixture = createFixture();
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/settings/institutions');
    fixture.detectChanges();
    await fixture.whenStable();
    const hub = fixture.nativeElement.querySelector('.settings-hub-nav');
    expect(hub).toBeTruthy();
    const tabs = hub?.querySelectorAll('a') ?? [];
    expect(tabs.length).toBe(6);
    expect(tabs[1].classList.contains('active')).toBe(true);
  });

  it('marks Desk active on desk queue route', async () => {
    const fixture = createFixture();
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/term/received');
    fixture.detectChanges();
    const links = fixture.nativeElement.querySelectorAll('.header-link');
    expect(links[0].classList.contains('active')).toBe(true);
    expect(links[1].classList.contains('active')).toBe(false);
  });

  it('Desk link uses remembered return URL after desk then settings', async () => {
    const fixture = createFixture();
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/term/assigned');
    await fixture.whenStable();
    await router.navigateByUrl('/settings/currencies');
    fixture.detectChanges();
    const deskLink = fixture.nativeElement.querySelector('.header-link') as HTMLAnchorElement;
    expect(deskLink.getAttribute('href')).toContain('/term/assigned');
  });

  it('Desk link falls back to oncall received when no prior desk visit', async () => {
    const fixture = createFixture();
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/settings/currencies');
    fixture.detectChanges();
    const deskLink = fixture.nativeElement.querySelector('.header-link') as HTMLAnchorElement;
    expect(deskLink.getAttribute('href')).toContain('/oncall/received');
  });

  it('hides desk nav on settings route', async () => {
    const fixture = createFixture();
    const router = TestBed.inject(Router);
    await router.navigateByUrl('/settings/currencies');
    fixture.detectChanges();
    await fixture.whenStable();
    expect(fixture.nativeElement.querySelector('.desk-nav')).toBeNull();
  });

  it('shows ON-CALL and Term primary tabs in main content', async () => {
    const fixture = createFixture();
    await fixture.whenStable();
    fixture.detectChanges();

    const main = fixture.nativeElement.querySelector('main') as HTMLElement;
    const primary = main.querySelectorAll('.desk-primary-tabs a');
    expect(primary.length).toBe(2);
    expect(primary[0].textContent?.trim()).toBe('ON-CALL');
    expect(primary[1].textContent?.trim()).toBe('Term');
    expect(fixture.nativeElement.querySelector('.workspace-nav')).toBeNull();
  });

  describe('scope switcher', () => {
    it('shows the server active scope as selected when options arrive after the value', async () => {
      const fixture = createFixture(CLIENT_REP);
      await fixture.whenStable();
      fixture.detectChanges();
      const select = fixture.nativeElement.querySelector(
        '[data-testid="scope-switcher"]',
      ) as HTMLSelectElement;
      expect(select.value).toBe('PAR:CLIENT_REPRESENTATIVE');
      expect(select.selectedOptions[0].value).toBe('PAR:CLIENT_REPRESENTATIVE');
    });

    it('re-scopes to a held scope and navigates to /client/orders for ClientRepresentative', async () => {
      const user = TestBed.inject(TraderContextService);
      const fixture = createFixture();
      const router = TestBed.inject(Router);
      await router.navigateByUrl('/term/received');
      fixture.detectChanges();

      const select = fixture.nativeElement.querySelector(
        '[data-testid="scope-switcher"]',
      ) as HTMLSelectElement;
      select.value = 'PAR:CLIENT_REPRESENTATIVE';
      select.dispatchEvent(new Event('change'));
      fixture.detectChanges();

      const req = httpMock.expectOne('/api/v1/session/scope');
      expect(req.request.headers.get('X-User-Id')).toBe('demo-trader');
      expect(req.request.body).toEqual({
        legalEntityCode: 'PAR',
        role: 'CLIENT_REPRESENTATIVE',
      });
      req.flush({ legalEntityCode: 'PAR', role: 'CLIENT_REPRESENTATIVE' });
      await fixture.whenStable();
      fixture.detectChanges();

      expect(user.activeScope()).toEqual({
        legalEntityCode: 'PAR',
        role: 'CLIENT_REPRESENTATIVE',
      });
      expect(router.url).toContain('/client/orders');
    });

    it('re-scopes to another held Trader scope without leaving desk', async () => {
      const user = TestBed.inject(TraderContextService);
      const fixture = createFixture(CLIENT_REP);
      const router = TestBed.inject(Router);
      await router.navigateByUrl('/settings/currencies');
      fixture.detectChanges();

      const select = fixture.nativeElement.querySelector(
        '[data-testid="scope-switcher"]',
      ) as HTMLSelectElement;
      select.value = 'LOC:TRADER';
      select.dispatchEvent(new Event('change'));
      fixture.detectChanges();

      const req = httpMock.expectOne('/api/v1/session/scope');
      req.flush({ legalEntityCode: 'LOC', role: 'TRADER' });
      await fixture.whenStable();
      fixture.detectChanges();

      expect(user.activeScope()).toEqual({ legalEntityCode: 'LOC', role: 'TRADER' });
      expect(router.url).toContain('/settings');
    });

    it('keeps active scope when re-scope to unheld scope is rejected', async () => {
      const user = TestBed.inject(TraderContextService);
      const fixture = createFixture();
      const previous = user.activeScope();

      const select = fixture.nativeElement.querySelector(
        '[data-testid="scope-switcher"]',
      ) as HTMLSelectElement;
      select.value = 'PAR:CLIENT_REPRESENTATIVE';
      select.dispatchEvent(new Event('change'));
      fixture.detectChanges();

      const req = httpMock.expectOne('/api/v1/session/scope');
      req.flush(
        { error: 'FORBIDDEN', message: 'Scope not held' },
        { status: 403, statusText: 'Forbidden' },
      );
      await fixture.whenStable();
      fixture.detectChanges();

      expect(user.activeScope()).toEqual(previous);
      expect(select.value).toBe(user.scopeKey(previous));
    });
  });

  describe('desk navigation highlighting', () => {
    let fixture: ComponentFixture<App>;
    let router: Router;

    beforeEach(async () => {
      fixture = createFixture();
      router = TestBed.inject(Router);
      fixture.detectChanges();
    });

    it('marks Term and Assigned active from /term/assigned', async () => {
      await router.navigateByUrl('/term/assigned');
      fixture.detectChanges();

      const el = fixture.nativeElement as HTMLElement;
      const primary = el.querySelectorAll('.desk-primary-tabs a');
      expect(primary[0].classList.contains('active')).toBe(false);
      expect(primary[1].classList.contains('active')).toBe(true);

      const sub = el.querySelectorAll('.desk-sub-tabs a');
      expect(sub[0].classList.contains('active')).toBe(false);
      expect(sub[1].classList.contains('active')).toBe(true);
      expect(sub[2].classList.contains('active')).toBe(false);
    });

    it('marks ON-CALL and Executed active from order-details URL query params', async () => {
      await router.navigateByUrl(
        '/orders/aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee?ws=oncall&queue=executed',
      );
      fixture.detectChanges();

      const el = fixture.nativeElement as HTMLElement;
      const primary = el.querySelectorAll('.desk-primary-tabs a');
      expect(primary[0].classList.contains('active')).toBe(true);
      expect(primary[1].classList.contains('active')).toBe(false);

      const sub = el.querySelectorAll('.desk-sub-tabs a');
      expect(sub[2].classList.contains('active')).toBe(true);
    });

    it('does not mark primary tabs active on order details without ws/queue', async () => {
      await router.navigateByUrl('/orders/aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee');
      fixture.detectChanges();

      const el = fixture.nativeElement as HTMLElement;
      const primary = el.querySelectorAll('.desk-primary-tabs a');
      expect(primary[0].classList.contains('active')).toBe(false);
      expect(primary[1].classList.contains('active')).toBe(false);
    });
  });
});
