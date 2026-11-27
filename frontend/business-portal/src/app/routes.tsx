import type { RouteObject } from 'react-router';
import { AppShell } from './AppShell';
import { Home, NotFound } from './pages';

export const routes: RouteObject[] = [
  {
    element: <AppShell />,
    children: [
      { index: true, element: <Home /> },
      { path: '*', element: <NotFound /> },
    ],
  },
];
