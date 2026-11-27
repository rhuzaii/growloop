export function Home() {
  return <p className="text-muted">Foundation ready. Features are added phase by phase.</p>;
}

export function NotFound() {
  return (
    <section aria-labelledby="not-found-title">
      <h2 id="not-found-title" className="text-lg font-medium">
        Page not found
      </h2>
    </section>
  );
}
