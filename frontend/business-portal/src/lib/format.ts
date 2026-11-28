/**
 * Display helpers. Money arrives as a two-decimal string (ADR-010 §1) and is only formatted here; any arithmetic
 * (the items preview) uses integer paise. The browser is never authoritative: the server validates every amount.
 */
const inr = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });
const dateTime = new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium', timeStyle: 'short', timeZone: 'Asia/Kolkata' });

export function formatMoney(amount: string): string {
  return inr.format(Number(amount));
}

export function formatDateTime(iso: string): string {
  return dateTime.format(new Date(iso));
}

const MONEY = /^(0|[1-9][0-9]{0,9})(\.[0-9]{1,2})?$/;

/** Same input rule as the contract: up to two decimals, never rounded. */
export function isMoney(value: string): boolean {
  return MONEY.test(value);
}

/** "12.5" → 1250 paise; null when the text is not a valid amount. */
export function toPaise(value: string): number | null {
  if (!isMoney(value)) return null;
  const [whole = '0', fraction = ''] = value.split('.');
  return Number(whole) * 100 + Number(fraction.padEnd(2, '0'));
}

export function paiseToAmount(paise: number): string {
  return `${Math.floor(paise / 100)}.${String(paise % 100).padStart(2, '0')}`;
}

/** Start of a calendar day in the café's time zone (Asia/Kolkata, Phase 3 D2) as a UTC instant. */
export function startOfDayIst(date: string): string {
  return new Date(`${date}T00:00:00+05:30`).toISOString();
}

/** The exclusive end of a calendar day (start of the next day) in Asia/Kolkata. */
export function endOfDayIst(date: string): string {
  return new Date(new Date(`${date}T00:00:00+05:30`).getTime() + 24 * 60 * 60 * 1000).toISOString();
}

export function shortId(id: string): string {
  return id.slice(0, 8);
}

export const CANCEL_REASONS: { code: 'ENTERED_IN_ERROR' | 'CUSTOMER_RETURNED' | 'DUPLICATE' | 'OTHER'; label: string }[] = [
  { code: 'ENTERED_IN_ERROR', label: 'Entered in error' },
  { code: 'CUSTOMER_RETURNED', label: 'Customer returned the items' },
  { code: 'DUPLICATE', label: 'Duplicate entry' },
  { code: 'OTHER', label: 'Other (explain)' },
];

export function reasonLabel(code: string | null | undefined): string {
  return CANCEL_REASONS.find((r) => r.code === code)?.label ?? code ?? '';
}
