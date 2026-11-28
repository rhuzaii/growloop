import { Link } from 'react-router';

export function NotFound() {
  return (
    <section aria-labelledby="not-found-title" className="mx-auto mt-12 max-w-md text-center">
      <h2 id="not-found-title" className="text-lg font-medium">Page not found</h2>
      <Link className="text-brand-700 underline" to="/login">Go to sign in</Link>
    </section>
  );
}
