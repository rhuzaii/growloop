import { Link } from 'react-router';

export function NotFound() {
  return (
    <section aria-labelledby="not-found-title">
      <h2 id="not-found-title" className="text-lg font-medium">Page not found</h2>
      <Link className="text-brand-700 underline" to="/login">Sign in</Link>
    </section>
  );
}
