/** Normalizes Indian mobile input to E.164 (+91XXXXXXXXXX); accepts full E.164 for other countries. */
export function toE164(input: string): string | null {
  const digits = input.replace(/[\s()-]/g, '');
  if (/^\+[1-9]\d{7,14}$/.test(digits)) return digits;
  if (/^[6-9]\d{9}$/.test(digits)) return `+91${digits}`;
  if (/^0[6-9]\d{9}$/.test(digits)) return `+91${digits.slice(1)}`;
  return null;
}
