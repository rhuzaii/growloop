import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useSearchParams } from 'react-router';
import { Alert, Button, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import type { MyChallenge, MyStreak } from '../../lib/api/types';
import { knownCafes } from '../../lib/cafes';
import { formatDateTime } from '../../lib/format';
import { achievementText, bonusStatus, ICONS, METRIC_UNIT, rewardText } from './engagementLabels';
import { MissionItem } from './MissionItem';
import { ProgressBar } from './ProgressBar';

/** Missions, challenges, visit streak, badges and achievements at one café. Everything shown is computed by the server. */
export function ProgressPage() {
  const [params, setParams] = useSearchParams();
  const profile = useQuery({ queryKey: ['me'], queryFn: api.me, retry: false });
  const memberships = (profile.data?.memberships ?? []).filter((m) => m.membershipStatus === 'ACTIVE');
  const selected = params.get('cafe') ?? memberships[0]?.businessId ?? null;
  const names = new Map(knownCafes().map((c) => [c.businessId, c.name]));
  const enabled = !!selected;
  const cafe = selected as string;
  const streak = useQuery({ queryKey: ['engagement', 'streak', selected], queryFn: () => api.myStreak(cafe), enabled });
  const available = useQuery({ queryKey: ['engagement', 'missions', selected, 'AVAILABLE'], queryFn: () => api.myMissions(cafe, 'AVAILABLE'), enabled });
  const completed = useQuery({ queryKey: ['engagement', 'missions', selected, 'COMPLETED'], queryFn: () => api.myMissions(cafe, 'COMPLETED'), enabled });
  const challenges = useQuery({ queryKey: ['engagement', 'challenges', selected], queryFn: () => api.myChallenges(cafe), enabled });
  const badges = useQuery({ queryKey: ['engagement', 'badges', selected], queryFn: () => api.myBadges(cafe), enabled });
  const achievements = useQuery({ queryKey: ['engagement', 'achievements', selected], queryFn: () => api.myAchievements(cafe), enabled });

  if (profile.isPending) return <Spinner />;
  if (profile.isError) return <Alert>{errorMessage(profile.error)}</Alert>;
  if (!selected) return <Alert kind="info">Join a café to start missions and collect badges.</Alert>;

  return (
    <>
      <h2 className="mb-4 text-2xl font-semibold">Progress</h2>
      {memberships.length > 1 && (
        <div className="mb-4">
          <label htmlFor="cafe" className="mb-1 block text-sm font-medium">Café</label>
          <select id="cafe" value={selected} onChange={(e) => setParams({ cafe: e.target.value })} className="w-full rounded-md border border-gray-300 px-3 py-2 text-base">
            {memberships.map((m, n) => <option key={m.businessId} value={m.businessId}>{names.get(m.businessId) ?? `Café ${n + 1}`}</option>)}
          </select>
        </div>
      )}

      <Card title="Visit streak">
        {streak.isPending && <Spinner label="Loading your streak…" />}
        {streak.isError && <Alert>{errorMessage(streak.error)}</Alert>}
        {streak.data && <StreakView streak={streak.data} />}
      </Card>

      <Card title="Missions">
        {available.isPending && <Spinner label="Loading missions…" />}
        {available.isError && <Alert>{errorMessage(available.error)}</Alert>}
        {available.data && available.data.length === 0 && <p className="text-sm text-muted">No missions right now. Check back soon.</p>}
        <div className="divide-y divide-gray-100">{available.data?.map((m) => <MissionItem key={m.missionId} mission={m} />)}</div>
      </Card>

      {challenges.data && challenges.data.length > 0 && (
        <Card title="Challenges">
          <div className="divide-y divide-gray-100">{challenges.data.map((c) => <ChallengeItem key={c.challengeId} challenge={c} />)}</div>
        </Card>
      )}
      {challenges.isError && <Alert>{errorMessage(challenges.error)}</Alert>}

      <Card title="Badges">
        {badges.isPending && <Spinner label="Loading badges…" />}
        {badges.isError && <Alert>{errorMessage(badges.error)}</Alert>}
        {badges.data && badges.data.length === 0 && <p className="text-sm text-muted">This café has no badges yet.</p>}
        {badges.data && badges.data.length > 0 && (
          <ul aria-label="Badge collection" className="grid grid-cols-2 gap-3">
            {badges.data.map((b) => (
              <li key={b.badgeId} className={`rounded-lg border p-3 text-sm ${b.unlocked ? 'border-brand-600 bg-white' : 'border-gray-200 bg-gray-50 text-muted'}`}>
                <p className={`text-2xl ${b.unlocked ? '' : 'opacity-40 grayscale'}`} aria-hidden="true">{ICONS[b.icon] ?? '🏅'}</p>
                <p className="font-medium">{b.name}</p>
                <p className="text-xs">{b.unlocked ? `Unlocked ${b.unlockedAt ? formatDateTime(b.unlockedAt) : ''}`
                  : `Locked: ${b.current} of ${b.condition.threshold} ${METRIC_UNIT[b.condition.metric] ?? ''}`}</p>
              </li>
            ))}
          </ul>
        )}
      </Card>

      {completed.data && completed.data.length > 0 && (
        <Card title="Completed missions">
          <div className="divide-y divide-gray-100">{completed.data.map((m) => <MissionItem key={m.missionId} mission={m} />)}</div>
        </Card>
      )}

      <Card title="Achievements">
        {achievements.isPending && <Spinner />}
        {achievements.isError && <Alert>{errorMessage(achievements.error)}</Alert>}
        {achievements.data && achievements.data.items.length === 0 && <p className="text-sm text-muted">Your achievements will appear here.</p>}
        <ul className="divide-y divide-gray-100 text-sm" aria-label="Achievement history">
          {achievements.data?.items.map((a) => (
            <li key={a.achievementId} className="flex justify-between gap-2 py-2"><span>{achievementText(a)}</span>
              <span className="text-xs text-muted">{formatDateTime(a.unlockedAt)}</span></li>
          ))}
        </ul>
      </Card>
    </>
  );
}

function StreakView({ streak: s }: { streak: MyStreak }) {
  if (!s.enabled) return <p className="text-sm text-muted">This café does not track visit streaks.</p>;
  const visited = new Set(s.recentVisitDays);
  const days = Array.from({ length: 14 }, (_, i) => {
    const d = new Date(`${s.today}T00:00:00Z`);
    d.setUTCDate(d.getUTCDate() - (13 - i));
    return d.toISOString().slice(0, 10);
  });
  return (
    <>
      <div className="mb-3 flex gap-6">
        <div><p className="text-3xl font-semibold" aria-label="Current streak">🔥 {s.current}</p><p className="text-xs text-muted">day{s.current === 1 ? '' : 's'} now</p></div>
        <div><p className="text-3xl font-semibold" aria-label="Longest streak">{s.longest}</p><p className="text-xs text-muted">longest</p></div>
      </div>
      {s.status === 'BROKEN' && <p className="mb-2 text-sm">Your streak ended. Visit today to start a new one.</p>}
      {s.status === 'NONE' && <p className="mb-2 text-sm">Visit on consecutive days to build a streak.</p>}
      <p className="text-sm text-muted">
        {s.lastVisitDate ? `Last visit ${s.lastVisitDate}. ` : ''}
        {s.nextMilestone ? `Next milestone: ${s.nextMilestone} days.` : ''}
        {s.allowedGapDays > 0 ? ` You can miss up to ${s.allowedGapDays} day${s.allowedGapDays === 1 ? '' : 's'} between visits.` : ''}
      </p>
      <ol aria-label="Last 14 days" className="mt-3 flex gap-1">
        {days.map((d) => (
          <li key={d} title={d} aria-label={`${d}: ${visited.has(d) ? 'visited' : 'no visit'}`}
            className={`h-4 flex-1 rounded-sm ${visited.has(d) ? 'bg-brand-600' : 'bg-gray-100'}`} />
        ))}
      </ol>
    </>
  );
}

function ChallengeItem({ challenge: c }: { challenge: MyChallenge }) {
  const queryClient = useQueryClient();
  const [problem, setProblem] = useState<string | null>(null);
  const join = useMutation({
    mutationFn: () => api.joinChallenge(c.challengeId),
    onSuccess: () => { setProblem(null); void queryClient.invalidateQueries({ queryKey: ['engagement'] }); },
    onError: (e) => setProblem(errorMessage(e)),
  });
  const reward = rewardText(c.outcome);
  const bonus = bonusStatus(c);
  return (
    <article aria-label={c.name} className="py-3 text-sm">
      <p className="font-medium">{c.name}{c.status === 'COMPLETED' ? ' ✓' : ''}</p>
      <p className="text-xs text-muted">Complete: {c.missions.map((m) => m.name).join(', ')}</p>
      {reward && <p className="text-xs text-muted">Reward: {reward}</p>}
      {problem && <Alert>{problem}</Alert>}
      {c.status === 'NOT_JOINED' && c.joinable && <Button className="mt-2" disabled={join.isPending} onClick={() => join.mutate()}>Join challenge</Button>}
      {c.status !== 'NOT_JOINED' && (
        <>
          <ProgressBar percent={c.missionsTotal ? Math.floor((100 * c.missionsCompleted) / c.missionsTotal) : 0} label={`${c.name} progress`} />
          <p className="text-xs text-muted">{c.missionsCompleted} of {c.missionsTotal} missions completed</p>
        </>
      )}
      {bonus && <p className="mt-1 text-xs">{bonus}</p>}
    </article>
  );
}
