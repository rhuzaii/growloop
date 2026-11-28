import { describe, expect, it } from 'vitest';
import { toE164 } from './phone';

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
