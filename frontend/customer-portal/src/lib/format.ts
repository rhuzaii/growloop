/** Display only: amounts arrive as two-decimal strings (ADR-010 §1); the server is always authoritative. */
const inr = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });
const dateTime = new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium', timeStyle: 'short', timeZone: 'Asia/Kolkata' });

export function formatMoney(amount: string): string {
  return inr.format(Number(amount));
}

export function formatDateTime(iso: string): string {
  return dateTime.format(new Date(iso));
}
