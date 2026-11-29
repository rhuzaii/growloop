import type { RouteObject } from 'react-router';
import { Navigate } from 'react-router';
import { LoginPage } from '../features/auth/LoginPage';
import { HomeLayout } from '../features/home/HomeLayout';
import { HomePage } from '../features/home/HomePage';
import { LoyaltyPage } from '../features/home/LoyaltyPage';
import { ProfilePage } from '../features/home/ProfilePage';
import { PurchasesPage } from '../features/home/PurchasesPage';
import { JoinPage } from '../features/join/JoinPage';
import { AppShell } from './AppShell';
import { NotFound } from './pages';

export const routes: RouteObject[] = [
  {
    element: <AppShell />,
    children: [
      { index: true, element: <Navigate to="/home" replace /> },
      { path: 'join/:slug', element: <JoinPage /> },
      { path: 'login', element: <LoginPage /> },
      {
        path: 'home',
        element: <HomeLayout />,
        children: [
          { index: true, element: <HomePage /> },
          { path: 'loyalty', element: <LoyaltyPage /> },
          { path: 'purchases', element: <PurchasesPage /> },
          { path: 'profile', element: <ProfilePage /> },
        ],
      },
      { path: '*', element: <NotFound /> },
    ],
  },
];
