import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router, UrlTree } from '@angular/router';
import { clientRepresentativeGuard } from './client-representative.guard';
import { TraderContextService, type UserScope } from './trader-context.service';
import { traderDeskGuard } from './trader-desk.guard';

describe('role guards', () => {
  const active = signal<UserScope>({ legalEntityCode: 'LOC', role: 'TRADER' });

  function run(guard: typeof traderDeskGuard): boolean | UrlTree {
    return TestBed.runInInjectionContext(() => guard({} as never, {} as never)) as
      | boolean
      | UrlTree;
  }

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        {
          provide: TraderContextService,
          useValue: {
            isClientRepresentative: () => active().role === 'CLIENT_REPRESENTATIVE',
            isTrader: () => active().role === 'TRADER',
          },
        },
      ],
    });
  });

  it('traderDeskGuard lets a Trader through', () => {
    active.set({ legalEntityCode: 'LOC', role: 'TRADER' });
    expect(run(traderDeskGuard)).toBe(true);
  });

  it('traderDeskGuard redirects a client rep to /client/orders', () => {
    active.set({ legalEntityCode: 'PAR', role: 'CLIENT_REPRESENTATIVE' });
    const result = run(traderDeskGuard) as UrlTree;
    expect(TestBed.inject(Router).serializeUrl(result)).toBe('/client/orders');
  });

  it('clientRepresentativeGuard lets a client rep through', () => {
    active.set({ legalEntityCode: 'PAR', role: 'CLIENT_REPRESENTATIVE' });
    expect(run(clientRepresentativeGuard)).toBe(true);
  });

  it('clientRepresentativeGuard redirects a Trader to the desk', () => {
    active.set({ legalEntityCode: 'LOC', role: 'TRADER' });
    const result = run(clientRepresentativeGuard) as UrlTree;
    expect(TestBed.inject(Router).serializeUrl(result)).toBe('/oncall/received');
  });
});
