import { useQuery } from '@tanstack/react-query';
import { Link, useParams } from 'react-router';
import { Alert, Card, Spinner } from '../../components/ui';
import { api } from '../../lib/api/endpoints';
import { errorMessage } from '../../lib/api/problem';
import { MissionItem } from './MissionItem';

/** One mission's details and your progress. */
export function MissionDetailPage() {
  const { missionId } = useParams();
  const mission = useQuery({ queryKey: ['engagement', 'mission', missionId], queryFn: () => api.myMission(missionId as string) });
  return (
    <>
      <p className="mb-3 text-sm"><Link to="/home/progress" className="text-brand-700 underline">Back to progress</Link></p>
      {mission.isPending && <Spinner label="Loading mission…" />}
      {mission.isError && <Alert>{errorMessage(mission.error)}</Alert>}
      {mission.data && <Card title="Mission"><MissionItem mission={mission.data} detail /></Card>}
    </>
  );
}
