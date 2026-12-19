import { Injectable, inject, signal } from '@angular/core';
import { SessionApiService, type UserRole } from '../api/session-api.service';

const USER_ID_KEY = 'mmx-user-id';
const LEGACY_USER_ID_KEY = 'mmx-trader-id';
const ACTIVE_SCOPE_KEY = 'mmx-active-scope';

export interface UserScope {
  legalEntityCode: string;
  role: UserRole;
}

const DEFAULT_USER_ID = 'demo-trader';

/** Pre-load fallback for the active scope only; held scopes always come from the server. */
// eslint-disable-next-line no-restricted-syntax -- pre-load fallback only; the server's scope replaces it
const DEFAULT_ACTIVE_SCOPE: UserScope = { legalEntityCode: 'LOC', role: 'TRADER' };

/**
 * MMXUser identity for `X-User-Id` on trader/settings API calls.
 * Active `(legalEntityCode, role)` is session-carried on the server; the shell
 * persists a local mirror for navigation gating and the scope switcher.
 */
@Injectable({ providedIn: 'root' })
export class TraderContextService {
  private readonly sessionApi = inject(SessionApiService);

  readonly userId = signal<string>(this.readStoredUserId());
  /** @deprecated Use `userId` — kept for gradual migration in templates. */
  readonly traderId = this.userId;

  readonly heldScopes = signal<UserScope[]>([]);
  readonly activeScope = signal<UserScope>(this.readActiveScope());

  setUserId(id: string): void {
    const trimmed = id.trim();
    if (trimmed.length === 0) {
      return;
    }
    sessionStorage.setItem(USER_ID_KEY, trimmed);
    this.userId.set(trimmed);
  }

  /** @deprecated Use `setUserId`. */
  setTraderId(id: string): void {
    this.setUserId(id);
  }

  bindActiveScope(scope: UserScope): void {
    sessionStorage.setItem(ACTIVE_SCOPE_KEY, JSON.stringify(scope));
    this.activeScope.set(scope);
  }

  /**
   * Reads the held scopes and the active scope from the server. A failed load keeps the
   * last known list (never invents scopes).
   */
  loadScopes(): void {
    const requestedUserId = this.userId();
    this.sessionApi.listScopes(requestedUserId).subscribe({
      next: (response) => {
        if (requestedUserId !== this.userId()) {
          return; // stale: the user changed while this request was in flight
        }
        this.heldScopes.set(
          response.heldScopes.map((s) => ({ legalEntityCode: s.legalEntityCode, role: s.role })),
        );
        this.bindActiveScope({
          legalEntityCode: response.activeScope.legalEntityCode,
          role: response.activeScope.role,
        });
      },
      error: () => {
        /* keep last known scopes */
      },
    });
  }

  scopeKey(scope: UserScope): string {
    return `${scope.legalEntityCode}:${scope.role}`;
  }

  isTrader(): boolean {
    return this.activeScope().role === 'TRADER';
  }

  isClientRepresentative(): boolean {
    return this.activeScope().role === 'CLIENT_REPRESENTATIVE';
  }

  private readStoredUserId(): string {
    if (typeof sessionStorage === 'undefined') {
      return DEFAULT_USER_ID;
    }
    return (
      sessionStorage.getItem(USER_ID_KEY) ??
      sessionStorage.getItem(LEGACY_USER_ID_KEY) ??
      DEFAULT_USER_ID
    );
  }

  private readActiveScope(): UserScope {
    if (typeof sessionStorage === 'undefined') {
      return DEFAULT_ACTIVE_SCOPE;
    }
    const raw = sessionStorage.getItem(ACTIVE_SCOPE_KEY);
    if (!raw) {
      return DEFAULT_ACTIVE_SCOPE;
    }
    try {
      const parsed = JSON.parse(raw) as UserScope;
      if (parsed?.legalEntityCode && parsed?.role) {
        return parsed;
      }
    } catch {
      /* fall through */
    }
    return DEFAULT_ACTIVE_SCOPE;
  }
}
