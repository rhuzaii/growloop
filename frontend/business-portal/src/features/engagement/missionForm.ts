import type { Goal, Metric, Mission, MissionRequest } from '../../lib/api/types';
import { endOfDayIst, paiseToAmount, startOfDayIst, toPaise } from '../../lib/format';

export interface GoalState { metric: Metric; target: string; withinDays: string }

export interface MissionFormState {
  name: string; description: string; category: string; type: Metric | 'COMBINATION'; goals: GoalState[]; minimum: string; startsOn: string;
  endsOn: string; participation: 'AUTO' | 'JOIN_REQUIRED'; maxParticipants: string; bonus: string;
}

const today = () => new Date(Date.now() + 5.5 * 3600 * 1000).toISOString().slice(0, 10);

export const EMPTY_MISSION: MissionFormState = {
  name: '', description: '', category: '', type: 'VISIT_COUNT', goals: [{ metric: 'VISIT_COUNT', target: '3', withinDays: '' }], minimum: '0',
  startsOn: today(), endsOn: '', participation: 'JOIN_REQUIRED', maxParticipants: '', bonus: '',
};

function istDate(iso: string, exclusiveEnd: boolean): string {
  return new Date(new Date(iso).getTime() - (exclusiveEnd ? 1 : 0) + 5.5 * 3600 * 1000).toISOString().slice(0, 10);
}

export function fromMission(m: Mission): MissionFormState {
  return {
    name: m.name, description: m.description ?? '', category: m.category ?? '', type: m.type,
    goals: m.goals.map((g) => ({ metric: g.metric, target: String(g.target), withinDays: g.withinDays ? String(g.withinDays) : '' })),
    minimum: m.minimumPurchaseAmount, startsOn: istDate(m.startsAt, false), endsOn: m.endsAt ? istDate(m.endsAt, true) : '',
    participation: m.participation, maxParticipants: m.maxParticipants ? String(m.maxParticipants) : '',
    bonus: m.outcome.kind === 'LOYALTY_BONUS' ? String(m.outcome.amount ?? '') : '',
  };
}

type Errors = Partial<Record<string, string>>;

function whole(text: string, min: number, max: number): number | null {
  const n = Number(text.trim());
  return text.trim() !== '' && Number.isInteger(n) && n >= min && n <= max ? n : null;
}

/** Quick client checks; the server validates everything again and alone decides progress and completion. */
export function buildMissionRequest(f: MissionFormState): { request?: MissionRequest; errors: Errors } {
  const errors: Errors = {};
  if (f.name.trim().length < 2) errors.name = 'Enter a mission name (at least 2 characters).';
  const goals: Goal[] = [];
  f.goals.forEach((g, i) => {
    const target = whole(g.target, 1, 1000);
    if (target === null) errors[`goal${i}`] = 'Enter a whole number from 1 to 1,000.';
    const within = g.metric === 'PURCHASE_COUNT' && g.withinDays.trim() !== '' ? whole(g.withinDays, 1, 90) : null;
    if (g.metric === 'PURCHASE_COUNT' && g.withinDays.trim() !== '' && within === null) errors[`within${i}`] = 'Days: 1 to 90, or leave empty.';
    goals.push({ metric: g.metric, target: target ?? 1, withinDays: within });
  });
  if (f.type === 'COMBINATION' && new Set(f.goals.map((g) => g.metric)).size !== f.goals.length) errors.goals = 'Each goal must use a different measure.';
  if (f.type === 'COMBINATION' && f.goals.length < 2) errors.goals = 'A combination needs 2 or 3 goals.';
  const paise = toPaise(f.minimum.trim());
  if (paise === null) errors.minimum = 'Enter an amount, for example 100 or 99.50.';
  if (!f.startsOn) errors.startsOn = 'Choose a start date.';
  if (f.endsOn && f.startsOn && f.endsOn < f.startsOn) errors.endsOn = 'The last day must be on or after the first day.';
  const max = f.maxParticipants.trim() === '' ? null : whole(f.maxParticipants, 1, 1_000_000);
  if (f.maxParticipants.trim() !== '' && max === null) errors.maxParticipants = 'Leave empty for no limit, or enter a whole number.';
  const bonus = f.bonus.trim() === '' ? null : whole(f.bonus, 1, 10000);
  if (f.bonus.trim() !== '' && bonus === null) errors.bonus = 'Leave empty for no bonus, or enter 1 to 10,000.';
  if (Object.keys(errors).length > 0 || paise === null) return { errors };
  return {
    errors,
    request: {
      name: f.name.trim(), description: f.description.trim() || null, category: f.category.trim() || null, type: f.type, goals,
      minimumPurchaseAmount: paiseToAmount(paise), startsAt: startOfDayIst(f.startsOn), endsAt: f.endsOn ? endOfDayIst(f.endsOn) : null,
      participation: f.participation, maxParticipants: max,
      outcome: bonus === null ? { kind: 'NONE', amount: null } : { kind: 'LOYALTY_BONUS', amount: bonus },
    },
  };
}
