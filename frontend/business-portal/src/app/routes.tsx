import type { RouteObject } from 'react-router';
import { Navigate } from 'react-router';
import { ActivatePage } from '../features/auth/ActivatePage';
import { LoginPage } from '../features/auth/LoginPage';
import { RegisterPage } from '../features/auth/RegisterPage';
import { SelectBusinessPage } from '../features/auth/SelectBusinessPage';
import { DashboardLayout } from '../features/dashboard/DashboardLayout';
import { OverviewPage } from '../features/dashboard/OverviewPage';
import { SettingsPage } from '../features/dashboard/SettingsPage';
import { StaffPage } from '../features/dashboard/StaffPage';
import { AppShell } from './AppShell';
import { NotFound } from './pages';

export const routes: RouteObject[] = [
  { path: '/', element: <Navigate to="/app" replace /> },
  {
    element: <AppShell />,
    children: [
      { path: '/login', element: <LoginPage /> },
      { path: '/register', element: <RegisterPage /> },
      { path: '/activate', element: <ActivatePage /> },
      { path: '/select-business', element: <SelectBusinessPage /> },
      { path: '*', element: <NotFound /> },
    ],
  },
  {
    path: '/app',
    element: <DashboardLayout />,
    children: [
      { index: true, element: <OverviewPage /> },
      { path: 'staff', element: <StaffPage /> },
      { path: 'settings', element: <SettingsPage /> },
    ],
  },
];
