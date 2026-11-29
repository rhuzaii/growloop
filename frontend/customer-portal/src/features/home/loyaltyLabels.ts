import type { MyLedgerEntry } from '../../lib/api/types';

export function unit(type: string, n: number): string {
  const word = type === 'STAMPS' ? 'stamp' : 'point';
  return `${n} ${word}${Math.abs(n) === 1 ? '' : 's'}`;
}

const ACTIVITY: Record<string, string> = { EARN: 'Earned', REVERSAL: 'Reversed (purchase cancelled)', ADJUSTMENT: 'Adjusted by the café', REDEEM: 'Redeemed', BONUS: 'Bonus for a mission or challenge' };

export function activityLabel(e: MyLedgerEntry): string {
  return ACTIVITY[e.entryType] ?? e.entryType;
}
