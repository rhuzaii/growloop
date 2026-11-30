/** Normalizes Indian mobile input to E.164 (+91XXXXXXXXXX); accepts full E.164 for other countries. */
export function toE164(input: string): string | null {
  const digits = input.replace(/[\s()-]/g, '');
  if (/^\+[1-9]\d{7,14}$/.test(digits)) return digits;
  if (/^[6-9]\d{9}$/.test(digits)) return `+91${digits}`;
  if (/^0[6-9]\d{9}$/.test(digits)) return `+91${digits.slice(1)}`;
  return null;
}

/** Shows only the last four digits, for example "+91 ******3210". */
export function maskMobile(e164: string): string {
  const digits = e164.replace(/^\+/, '');
  const country = digits.length > 10 ? digits.slice(0, digits.length - 10) : '';
  const national = digits.slice(country.length);
  return `${country ? `+${country} ` : ''}${'*'.repeat(Math.max(national.length - 4, 0))}${national.slice(-4)}`;
}
