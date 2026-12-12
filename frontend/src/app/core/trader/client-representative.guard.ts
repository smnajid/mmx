import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { TraderContextService } from './trader-context.service';

/** Blocks the client order list for Trader sessions; sends them to the desk. */
export const clientRepresentativeGuard: CanActivateFn = () => {
  const user = inject(TraderContextService);
  const router = inject(Router);
  if (user.isClientRepresentative()) {
    return true;
  }
  return router.parseUrl('/oncall/received');
};
