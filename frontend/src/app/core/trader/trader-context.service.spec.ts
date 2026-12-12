import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { TraderContextService } from './trader-context.service';

describe('TraderContextService', () => {
  let httpMock: HttpTestingController;

  function create(): TraderContextService {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    httpMock = TestBed.inject(HttpTestingController);
    return TestBed.inject(TraderContextService);
  }

  beforeEach(() => sessionStorage.clear());

  afterEach(() => httpMock.verify());

  it('has no hard-coded held scopes before the first load', () => {
    const svc = create();
    expect(svc.heldScopes()).toEqual([]);
  });

  it('ignores a stale mmx-held-scopes entry in session storage', () => {
    sessionStorage.setItem(
      'mmx-held-scopes',
      JSON.stringify([{ legalEntityCode: 'XXX', role: 'TRADER' }]),
    );
    const svc = create();
    expect(svc.heldScopes()).toEqual([]);
  });

  it('loadScopes sets heldScopes and activeScope from the server', () => {
    const svc = create();
    svc.setUserId('alice');
    svc.loadScopes();

    const req = httpMock.expectOne('/api/v1/session/scopes');
    expect(req.request.headers.get('X-User-Id')).toBe('alice');
    req.flush({
      heldScopes: [
        { legalEntityCode: 'CGD', role: 'CLIENT_REPRESENTATIVE' },
        { legalEntityCode: 'CGE', role: 'TRADER' },
      ],
      activeScope: { legalEntityCode: 'CGD', role: 'CLIENT_REPRESENTATIVE' },
    });

    expect(svc.heldScopes()).toEqual([
      { legalEntityCode: 'CGD', role: 'CLIENT_REPRESENTATIVE' },
      { legalEntityCode: 'CGE', role: 'TRADER' },
    ]);
    expect(svc.activeScope()).toEqual({ legalEntityCode: 'CGD', role: 'CLIENT_REPRESENTATIVE' });
    expect(svc.isClientRepresentative()).toBe(true);
    expect(JSON.parse(sessionStorage.getItem('mmx-active-scope')!)).toEqual({
      legalEntityCode: 'CGD',
      role: 'CLIENT_REPRESENTATIVE',
    });
  });

  it('keeps the last known scopes when a later load fails', () => {
    const svc = create();
    svc.loadScopes();
    httpMock.expectOne('/api/v1/session/scopes').flush({
      heldScopes: [{ legalEntityCode: 'LOC', role: 'TRADER' }],
      activeScope: { legalEntityCode: 'LOC', role: 'TRADER' },
    });

    svc.loadScopes();
    httpMock
      .expectOne('/api/v1/session/scopes')
      .flush({ error: 'UNAUTHORIZED' }, { status: 401, statusText: 'Unauthorized' });

    expect(svc.heldScopes()).toEqual([{ legalEntityCode: 'LOC', role: 'TRADER' }]);
    expect(svc.activeScope()).toEqual({ legalEntityCode: 'LOC', role: 'TRADER' });
  });

  it('does not invent scopes when the first load fails', () => {
    const svc = create();
    svc.loadScopes();
    httpMock
      .expectOne('/api/v1/session/scopes')
      .flush({ error: 'x' }, { status: 500, statusText: 'Server Error' });
    expect(svc.heldScopes()).toEqual([]);
  });

  it('ignores a scopes response for a user that is no longer current', () => {
    const svc = create();
    svc.setUserId('alice');
    svc.loadScopes();
    svc.setUserId('bob');
    svc.loadScopes();
    const reqs = httpMock.match('/api/v1/session/scopes');
    const bobReq = reqs.find((r) => r.request.headers.get('X-User-Id') === 'bob')!;
    const aliceReq = reqs.find((r) => r.request.headers.get('X-User-Id') === 'alice')!;
    bobReq.flush({
      heldScopes: [{ legalEntityCode: 'BOB', role: 'TRADER' }],
      activeScope: { legalEntityCode: 'BOB', role: 'TRADER' },
    });
    if (!aliceReq.cancelled) {
      aliceReq.flush({
        heldScopes: [{ legalEntityCode: 'ALI', role: 'TRADER' }],
        activeScope: { legalEntityCode: 'ALI', role: 'TRADER' },
      });
    }
    expect(svc.heldScopes()).toEqual([{ legalEntityCode: 'BOB', role: 'TRADER' }]);
    expect(svc.activeScope().legalEntityCode).toBe('BOB');
  });
});
