import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router';
import { api } from '../../lib/api/endpoints';
import { ProgressBar } from './ProgressBar';

/** Small home-page view of streak, badges and the closest mission at one café. Quiet when engagement is unavailable. */
export function EngagementSummary({ businessId }: { businessId: string }) {
  const summary = useQuery({ queryKey: ['engagement', 'summary', businessId], queryFn: () => api.myEngagement(businessId), retry: false });
  if (!summary.data) return null;
  const s = summary.data;
  const next = [...s.activeMissions].filter((m) => m.status === 'IN_PROGRESS').sort((a, b) => b.progress.percent - a.progress.percent)[0];
  return (
    <section aria-label="Your progress" className="mt-3 rounded-md bg-gray-50 p-3 text-sm">
      <p>
        {s.streak.enabled && <span className="mr-4">🔥 {s.streak.current}-day streak</span>}
        <span>🏅 {s.badgesUnlocked} of {s.badgesTotal} badges</span>
      </p>
      {next && (
        <div className="mt-2">
          <p className="text-xs">{next.name}: {next.progress.percent}%</p>
          <ProgressBar percent={next.progress.percent} label={`${next.name} progress`} />
        </div>
      )}
      <Link className="text-brand-700 underline" to={`/home/progress?cafe=${businessId}`}>Missions and badges</Link>
    </section>
  );
}
