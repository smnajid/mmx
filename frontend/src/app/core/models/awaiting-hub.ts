/** How often a view re-reads the clock while showing a wait. */
export const TICK_MS = 30_000;

/** Wait of a client-side order on its TradingHub: "38s", "47m", "2h 14m". */
export function formatWait(ms: number): string {
  const seconds = Math.max(0, Math.floor(ms / 1000));
  if (seconds < 60) {
    return `${seconds}s`;
  }
  const minutes = Math.floor(seconds / 60);
  return minutes < 60 ? `${minutes}m` : `${Math.floor(minutes / 60)}h ${minutes % 60}m`;
}

const ISO_DURATION = /^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?)?$/;

/** True once more than the ISO-8601 duration `threshold` has passed since `since`. */
export function isOverdue(since: string, threshold: string | null | undefined, now: number): boolean {
  const match = ISO_DURATION.exec(threshold ?? '');
  if (!match || !match.slice(1).some(Boolean)) {
    return false;
  }
  const [, days = 0, hours = 0, minutes = 0, seconds = 0] = match;
  const limit = (((Number(days) * 24 + Number(hours)) * 60 + Number(minutes)) * 60 + Number(seconds)) * 1000;
  return now - Date.parse(since) > limit;
}
