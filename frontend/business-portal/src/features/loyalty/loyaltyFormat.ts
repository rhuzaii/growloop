import type { EarningRule, LedgerEntry } from '../../lib/api/types';
import { formatMoney } from '../../lib/format';

export function unit(type: string, n: number): string {
  const word = type === 'STAMPS' ? 'stamp' : 'point';
  return `${n} ${word}${Math.abs(n) === 1 ? '' : 's'}`;
}

const ENTRY: Record<string, string> = { EARN: 'earned', REVERSAL: 'reversed', ADJUSTMENT: 'adjusted', REDEEM: 'redeemed', BONUS: 'bonus (engagement)' };

/** "Stamp earned", "Points reversed", … (ADR-010 entry types shown with the program's loyalty type, Phase 4 L9). */
export function entryLabel(entry: Pick<LedgerEntry, 'entryType' | 'loyaltyType'>): string {
  const noun = entry.loyaltyType === 'STAMPS' ? 'Stamp' : 'Points';
  return `${noun} ${ENTRY[entry.entryType] ?? entry.entryType.toLowerCase()}`;
}

export function signed(n: number): string {
  return n > 0 ? `+${n}` : String(n);
}

/** A plain-language summary of a rule, e.g. "1 stamp per purchase of ₹100.00 or more". */
export function ruleSummary(rule: EarningRule): string {
  const minimum = Number(rule.minimumPurchaseAmount) > 0 ? ` of ${formatMoney(rule.minimumPurchaseAmount)} or more` : '';
  if (rule.kind === 'ONE_STAMP_PER_ELIGIBLE_PURCHASE') return `1 stamp per purchase${minimum}`;
  return `${unit('POINTS', rule.pointsPerStep)} for every ${formatMoney(rule.amountStep)} spent${minimum ? `, on purchases${minimum}` : ''}`;
}
