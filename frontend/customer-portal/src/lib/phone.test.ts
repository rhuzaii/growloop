import { describe, expect, it } from 'vitest';
import { maskMobile, toE164 } from './phone';

describe('toE164', () => {
  it('normalizes Indian mobile numbers', () => {
    expect(toE164('98765 43210')).toBe('+919876543210');
    expect(toE164('098765-43210')).toBe('+919876543210');
    expect(toE164('+919876543210')).toBe('+919876543210');
  });
  it('rejects invalid numbers', () => {
    expect(toE164('12345')).toBeNull();
    expect(toE164('5876543210')).toBeNull();
  });
});

describe('maskMobile', () => {
  it('shows only the last four digits', () => {
    expect(maskMobile('+919876543210')).toBe('+91 ******3210');
    expect(maskMobile('+14155550123')).toBe('+1 ******0123');
  });
});
