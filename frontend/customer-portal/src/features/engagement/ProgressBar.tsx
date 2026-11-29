/** Server-computed progress, shown as a bar with its text (never computed here). */
export function ProgressBar({ percent, label }: { percent: number; label: string }) {
  return (
    <div className="my-2">
      <div role="progressbar" aria-label={label} aria-valuemin={0} aria-valuemax={100} aria-valuenow={percent}
        className="h-2 w-full overflow-hidden rounded-full bg-gray-100">
        <div className="h-full rounded-full bg-brand-600" style={{ width: `${Math.min(100, Math.max(0, percent))}%` }} />
      </div>
    </div>
  );
}
