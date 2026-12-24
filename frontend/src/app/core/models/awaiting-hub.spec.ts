import { formatWait, isOverdue } from './awaiting-hub';

const SECOND = 1000;
const MINUTE = 60 * SECOND;
const HOUR = 60 * MINUTE;

describe('formatWait', () => {
  it('renders seconds under a minute', () => {
    expect(formatWait(38 * SECOND)).toBe('38s');
    expect(formatWait(59_999)).toBe('59s');
  });

  it('renders whole minutes under an hour', () => {
    expect(formatWait(MINUTE)).toBe('1m');
    expect(formatWait(47 * MINUTE + 59 * SECOND)).toBe('47m');
  });

  it('renders hours and minutes', () => {
    expect(formatWait(2 * HOUR + 14 * MINUTE)).toBe('2h 14m');
    expect(formatWait(26 * HOUR)).toBe('26h 0m');
  });

  it('renders a negative wait (browser clock behind the server) as zero', () => {
    expect(formatWait(-5 * SECOND)).toBe('0s');
  });
});

describe('isOverdue', () => {
  const since = '2026-05-03T07:00:00Z';
  const after = (ms: number) => Date.parse(since) + ms;

  it.each([
    ['PT5M', 5 * MINUTE],
    ['PT4H', 4 * HOUR],
    ['PT1H30M', 90 * MINUTE],
    ['PT1M30.5S', 90_500],
    ['P1DT1H', 25 * HOUR],
  ])('is false exactly at the %s boundary and true past it', (threshold, ms) => {
    expect(isOverdue(since, threshold, after(ms))).toBe(false);
    expect(isOverdue(since, threshold, after(ms + 1))).toBe(true);
  });

  it('is never overdue against a threshold it cannot read', () => {
    expect(isOverdue(since, 'soon', after(100 * HOUR))).toBe(false);
  });
});
